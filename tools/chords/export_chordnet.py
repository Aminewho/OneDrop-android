"""
The desktop's chord network (lv_chordia's 5 ChordNet models) as one ONNX model.

    tools/.venv/Scripts/python tools/chords/export_chordnet.py [--check-songs N]

Writes tools/out/chords/chordnet.onnx:
  input  "cqt"   float32 [T, 288]: the |hybrid CQT| of the whole song (reference.hybrid_cqt),
                 one row per 512 samples at 22050 Hz, as lv_chordia's CQTV2 gives it
  output "probs" float32 [T, 100]: the 5 models' probabilities averaged, as
                 chord_recognition.py averages them: triad 0-72, bass 73-85, 7th 86-89,
                 9th 90-93, 11th 94-96, 13th 97-99 (each group sums to 1)
Like ChordNet.inference, the network sees CQT bins 18-269 only; each model runs over the
whole song at once (InstanceNorm over the whole song, a bidirectional LSTM), so the
result depends on all of it and can't be cut into pieces.

Then checks the model against lv_chordia's own PyTorch inference on the golden songs
(golden.py's probs.npy, computed by the desktop's Python), and reports whether fewer
models would give the same chords.

The model definition is lv_chordia's own (chordnet_ismir_naive.py, MIT License,
Copyright (c) 2023 Music X Lab), imported from the desktop's
Python folder without running its package (which needs librosa); the weights are the
desktop's (python-embed/share/lv-chordia/cache_data/*.sdict).
"""

import argparse
import json
import sys
import time
import types
from pathlib import Path

sys.dont_write_bytecode = True  # importing from the desktop's folder must not write .pyc files there

import numpy as np  # noqa: E402
import torch  # noqa: E402
import torch.nn as nn  # noqa: E402
import torch.nn.functional as F  # noqa: E402

HERE = Path(__file__).resolve().parent
OUT = HERE.parent / "out" / "chords"
GOLDEN = OUT / "golden"
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent))
from desktop import python_embed  # noqa: E402

import reference  # noqa: E402

MODEL_NAMES = ["joint_chord_net_ismir_naive_v1.0_reweight(0.0,10.0)_s%d.best" % i for i in range(5)]


def chordnet_class():
    """lv_chordia's ChordNet, without importing lv_chordia/__init__.py (librosa, pydub...)."""
    pkg = python_embed() / "Lib" / "site-packages" / "lv_chordia"
    for name, path in (("lv_chordia", pkg), ("lv_chordia.mir", pkg / "mir")):
        module = types.ModuleType(name)
        module.__path__ = [str(path)]
        sys.modules[name] = module
    sys.modules.setdefault("h5py", types.ModuleType("h5py"))  # only its training data storage uses it
    from lv_chordia.chordnet_ismir_naive import ChordNet, SHIFT_HIGH, SHIFT_STEP, SPEC_DIM

    assert (SHIFT_HIGH * SHIFT_STEP, SPEC_DIM) == (reference.NET_FIRST_BIN, reference.NET_BINS)
    return ChordNet


def load_models():
    ChordNet = chordnet_class()
    cache = python_embed() / "share" / "lv-chordia" / "cache_data"
    nets = []
    for name in MODEL_NAMES:
        net = ChordNet(None)
        state = torch.load(cache / f"{name}.sdict", map_location="cpu", weights_only=True)
        net.load_state_dict(state["net"])
        net.use_gpu = False
        nets.append(net.eval())
    return nets


class StableInstanceNorm(nn.Module):
    """
    InstanceNorm2d (no affine, biased variance), written out for ONNX Runtime. Its own
    InstanceNormalization loses precision over a whole song: on 22000 frames x 252 bins of values
    with mean 3 and deviation 0.5 it is off by 9e-4 (PyTorch, which accumulates in double: 1e-6),
    and the 10 normalizations of a model then moved the probabilities by up to 0.04. Here the
    sums run over frequency first (at most 252 values, in float), then over time in double (on
    the small [C, T] tensor of row sums); the variance comes from the centred values (no
    E[x^2] - E[x]^2 cancellation), their squares summed by ReduceL2 without being stored, so
    no more full-size tensors are alive at once than with InstanceNormalization.
    """

    def __init__(self, norm):
        super().__init__()
        assert isinstance(norm, nn.InstanceNorm2d) and not norm.affine and not norm.track_running_stats
        self.eps = norm.eps

    def forward(self, x):  # [1, C, T, F]
        f = x.shape[3]
        mean = x.mean(dim=3, keepdim=True).double().mean(dim=2, keepdim=True).float()
        d = x - mean
        row_sq = torch.linalg.vector_norm(d, ord=2, dim=3, keepdim=True)  # ONNX ReduceL2
        var = (row_sq.double() ** 2 / f).mean(dim=2, keepdim=True).float()
        return d / torch.sqrt(var + self.eps)


def stabilize_norms(net):
    block = net.audio_feature_block
    n = 0
    for name, module in list(block.named_children()):
        if isinstance(module, nn.InstanceNorm2d):
            setattr(block, name, StableInstanceNorm(module))
            n += 1
    return n


class Ensemble(nn.Module):
    """chord_recognition.py's loop: each model's 6 softmaxes (ChordNet.inference), averaged."""

    def __init__(self, nets):
        super().__init__()
        self.nets = nn.ModuleList(nets)

    def forward(self, cqt):
        first, n = reference.NET_FIRST_BIN, reference.NET_BINS
        x = cqt[:, first:first + n].unsqueeze(0)
        total = None
        for net in self.nets:
            heads = net(x)
            p = torch.cat([F.softmax(h, dim=1) for h in heads], dim=1)
            total = p if total is None else total + p
        return total / len(self.nets)


def weights_to_fp16(model, min_size=1024):
    """
    As tools/demucs/export_htdemucs.py: large float weights that float16 represents exactly are
    stored in float16, each followed by a Cast back to float (ONNX Runtime folds the casts at load,
    so it computes in float32 as before); the others stay float32.
    """
    from onnx import TensorProto, helper, numpy_helper

    graph = model.graph
    casts, keep = [], []
    exact = inexact = 0
    for init in graph.initializer:
        if init.data_type == TensorProto.FLOAT and np.prod(init.dims) >= min_size:
            arr = numpy_helper.to_array(init)
            half = arr.astype(np.float16)
            if np.array_equal(half.astype(np.float32), arr):
                keep.append(numpy_helper.from_array(half, init.name + "__fp16"))
                casts.append(helper.make_node("Cast", [init.name + "__fp16"], [init.name], to=TensorProto.FLOAT))
                exact += arr.size
                continue
            inexact += arr.size
        keep.append(init)
    print(f"float16 weights: {len(casts)} tensors, {exact / 1e6:.2f}M values; {inexact / 1e6:.2f}M values kept"
          " float32 (not exact in float16)")
    del graph.initializer[:]
    graph.initializer.extend(keep)
    nodes = casts + list(graph.node)
    del graph.node[:]
    graph.node.extend(nodes)
    return model


def golden_songs(limit=None):
    ids = sorted(p.name for p in GOLDEN.iterdir() if (p / "probs.npy").exists()) if GOLDEN.exists() else []
    return ids[:limit] if limit else ids


def heads_mean(per_model, models):
    """lv_chordia's average: np.mean over the models, head by head (float32)."""
    cuts = np.cumsum((0,) + reference.HEADS)
    return np.concatenate([np.mean([per_model[m][:, cuts[i]:cuts[i + 1]] for m in models], axis=0)
                           for i in range(6)], axis=1)


def check_against_lv_chordia(path, ids):
    import onnxruntime as ort

    sess = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
    results = {}
    for video_id in ids:
        d = GOLDEN / video_id
        cqt = np.load(d / "cqt.npy")
        per_model = np.load(d / "probs.npy")
        theirs = heads_mean(per_model, range(5))
        t = time.time()
        ours = sess.run(None, {"cqt": cqt})[0]
        seconds = time.time() - t
        diff = float(np.abs(ours - theirs).max())
        chords = reference.decode(ours)
        lv = json.loads((d / "chords_lv.json").read_text())
        same = reference.agreement(chords, lv)
        results[video_id] = {"max_abs_diff": diff, "agreement": same, "identical": chords == lv,
                             "onnx_seconds": round(seconds, 1), "frames": int(cqt.shape[0])}
        print(f"  {video_id}: {cqt.shape[0]} frames, ONNX {seconds:.1f} s, max |diff| vs lv_chordia {diff:.2e};"
              f" chords {'identical' if chords == lv else f'{100 * same:.2f} % the same'}")
    return results


def fewer_models(ids):
    """Report only: the chords from subsets of the 5 models, against all 5 (lv_chordia's own probabilities)."""
    import itertools

    print("fewer models (lv_chordia's probabilities, our HMM), share of time with the 5-model chord:")
    rows = {}
    for k in (1, 2, 3, 4):
        scores = []
        for video_id in ids:
            per_model = np.load(GOLDEN / video_id / "probs.npy")
            full = reference.decode(heads_mean(per_model, range(5)))
            for subset in itertools.combinations(range(5), k):
                scores.append(reference.agreement(reference.decode(heads_mean(per_model, subset)), full))
        rows[k] = (float(np.mean(scores)), float(np.min(scores)))
        print(f"  {k} model(s): mean {100 * rows[k][0]:.1f} %, worst {100 * rows[k][1]:.1f} % (over songs and subsets)")
    return rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--opset", type=int, default=17)
    ap.add_argument("--check-songs", type=int, default=0, help="check on this many golden songs (0: all)")
    ap.add_argument("--fewer", action="store_true", help="also report how chords change with fewer models")
    args = ap.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)

    nets = load_models()
    ids = golden_songs(args.check_songs or None)
    sample = torch.from_numpy(np.load(GOLDEN / ids[0] / "cqt.npy")[:3000]) if ids else torch.rand(3000, 288)
    with torch.no_grad():
        theirs = [np.concatenate(net.inference(sample), axis=1) for net in nets]
    n_norms = sum(stabilize_norms(net) for net in nets)
    model = Ensemble(nets).eval()
    n_params = sum(p.numel() for p in model.parameters())
    print(f"{len(nets)} models, {n_params / 1e6:.2f}M parameters (some unused by inference), {n_norms} InstanceNorms written out")

    # PyTorch: our wrapper (and norms) vs lv_chordia's ChordNet.inference, a sanity check.
    with torch.no_grad():
        ours = model(sample).numpy()
    print(f"wrapper vs ChordNet.inference (PyTorch, 3000 frames): max |diff| {np.abs(ours - heads_mean(theirs, range(5))).max():.2e}")

    path = OUT / "chordnet_fp32.onnx"
    t = time.time()
    torch.onnx.export(model, (sample,), str(path), input_names=["cqt"], output_names=["probs"],
                      dynamic_axes={"cqt": {0: "frames"}, "probs": {0: "frames"}},
                      opset_version=args.opset, dynamo=False, do_constant_folding=True)
    print(f"exported {path.name} in {time.time() - t:.0f} s, {path.stat().st_size / 1e6:.2f} MB")

    import onnx

    m = onnx.load(str(path))
    onnx.checker.check_model(m)
    final = OUT / "chordnet.onnx"
    onnx.save(weights_to_fp16(m), str(final))
    onnx.checker.check_model(str(final))
    ops = sorted({n.op_type for n in onnx.load(str(final)).graph.node})
    print(f"wrote {final.name}: {final.stat().st_size / 1e6:.2f} MB; operators: {', '.join(ops)}")
    path.unlink()

    if ids:
        print("against lv_chordia (desktop PyTorch), averaged probabilities and decoded chords:")
        results = check_against_lv_chordia(final, ids)
        (OUT / "export_check.json").write_text(json.dumps(results, indent=1))
        if args.fewer:
            fewer_models(ids)


if __name__ == "__main__":
    main()
