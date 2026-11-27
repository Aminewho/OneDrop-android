"""
Export htdemucs' core to ONNX, from the desktop's own model files.

    tools/.venv/Scripts/python tools/demucs/export_htdemucs.py [--fp16]

Writes tools/out/htdemucs.onnx (and with --fp16 htdemucs_fp16w.onnx, the one
the app uses), then checks on a random segment that the original model, the
NumPy pipeline around the PyTorch core and the same around ONNX Runtime agree.
"""

import argparse
import os
import sys
import time
from pathlib import Path

import numpy as np
import torch

HERE = Path(__file__).resolve().parent
OUT = HERE.parent / "out"

sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent))
from desktop import pretrained_models  # noqa: E402

# Same model files as the desktop app (PythonTools.java sets these); models it hasn't (the 6-stem
# one) download from Meta into tools/out/torch.
os.environ.setdefault("HF_HOME", str(pretrained_models() / "hf_cache"))
os.environ.setdefault("TORCH_HOME", str(OUT / "torch"))

import reference  # noqa: E402
from htdemucs_core import HTDemucsCore, band_decoder_convs, chunk_attention  # noqa: E402


def load_model(name="htdemucs"):
    """htdemucs (4 stems, the desktop's: its own files) or htdemucs_6s (6 stems, the Android app's
    since 2026-11-27: downloaded by demucs from Meta into tools/out/torch)."""
    from demucs.pretrained import get_model

    bag = get_model(name)
    assert len(bag.models) == 1
    model = bag.models[0].eval()
    assert model.samplerate == reference.SAMPLE_RATE
    assert int(model.segment * model.samplerate) == reference.SEGMENT
    assert (model.nfft, model.hop_length) == (reference.NFFT, reference.HOP)
    print(f"{name}: sources {list(model.sources)}, {sum(p.numel() for p in model.parameters()) / 1e6:.1f}M parameters")
    return bag, model


def torch_core(core):
    def run(mix, mag):
        with torch.no_grad():
            s, w = core(torch.from_numpy(mix), torch.from_numpy(mag))
        return s.numpy(), w.numpy()
    return run


def ort_core(path, threads=0):
    import onnxruntime as ort

    opts = ort.SessionOptions()
    if threads:
        opts.intra_op_num_threads = threads
    sess = ort.InferenceSession(str(path), opts, providers=["CPUExecutionProvider"])
    fp16 = sess.get_inputs()[0].type == "tensor(float16)"

    def run(mix, mag):
        dt = np.float16 if fp16 else np.float32
        s, w = sess.run(None, {"mix": mix.astype(dt), "mag": mag.astype(dt)})
        return s.astype(np.float32), w.astype(np.float32)
    return run


def weights_to_fp16(model, min_size=1024):
    """
    Store the large float weights in half precision, each followed by a Cast
    back to float: the file is half the size, and ONNX Runtime folds the casts
    when it loads the model, so it computes in float32 as before. Lossless
    here: the desktop's htdemucs weights are float16 already (the safetensors
    file holds only F16 tensors). Only tensors that float16 represents exactly
    are converted; the others (computed at export, like positional embeddings)
    and small ones stay float32.
    """
    from onnx import TensorProto, helper, numpy_helper

    graph = model.graph
    casts = []
    keep = []
    inexact = 0
    for init in graph.initializer:
        if init.data_type == TensorProto.FLOAT and np.prod(init.dims) >= min_size:
            arr = numpy_helper.to_array(init)
            half = arr.astype(np.float16)
            if np.array_equal(half.astype(np.float32), arr):
                keep.append(numpy_helper.from_array(half, init.name + "__fp16"))
                casts.append(helper.make_node("Cast", [init.name + "__fp16"], [init.name], to=TensorProto.FLOAT))
                continue
            inexact += arr.size
        keep.append(init)
    print(f"float16 weights: {len(casts)} tensors; {inexact / 1e6:.2f}M values kept float32 (not exact in float16)")
    del graph.initializer[:]
    graph.initializer.extend(keep)
    nodes = casts + list(graph.node)
    del graph.node[:]
    graph.node.extend(nodes)
    return model


def snr(ref, est):
    return 10 * np.log10(np.sum(ref ** 2) / max(np.sum((ref - est) ** 2), 1e-20))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--fp16", action="store_true", help="also write a half-precision copy")
    ap.add_argument("--opset", type=int, default=17)
    ap.add_argument("--name", default="htdemucs", help="htdemucs (4 stems) or htdemucs_6s (6 stems, the app's)")
    ap.add_argument("--attn-chunks", type=int, default=8,
                    help="compute attention this many query blocks at a time (memory); 0 = as the original")
    ap.add_argument("--conv-budget-mb", type=float, default=48,
                    help="compute the decoders' 3x3 convolutions in frequency bands whose unrolled input fits this (memory); 0 = as the original")
    args = ap.parse_args()
    OUT.mkdir(exist_ok=True)

    _, model = load_model(args.name)
    rng = np.random.default_rng(0)
    seg = (0.1 * rng.standard_normal((2, reference.SEGMENT))).astype(np.float32)
    _, mag = reference.spec(seg)
    with torch.no_grad():
        original = model(torch.from_numpy(seg[None])).numpy()[0]

    if args.attn_chunks:
        n = chunk_attention(model, args.attn_chunks)
        print(f"attention: {n} layers computed in {args.attn_chunks} blocks of queries")
    if args.conv_budget_mb:
        n = band_decoder_convs(model, args.conv_budget_mb)
        print(f"decoders: {n} 3x3 convolutions computed in bands of at most {args.conv_budget_mb:g} MB unrolled")
    core = HTDemucsCore(model).eval()

    # 1. The NumPy pipeline around the PyTorch core == the original model.
    ours = reference.separate_segment(seg, torch_core(core))
    print(f"NumPy steps + PyTorch core vs original model: SNR {snr(original, ours):.1f} dB")

    # 2. Export.
    path = OUT / f"{args.name}.onnx"
    t = time.time()
    torch.onnx.export(
        core,
        (torch.from_numpy(seg[None]), torch.from_numpy(mag)),
        str(path),
        input_names=["mix", "mag"],
        output_names=["spec", "wave"],
        opset_version=args.opset,
        dynamo=False,
        do_constant_folding=True,
    )
    print(f"exported {path.name} in {time.time() - t:.0f} s, {path.stat().st_size / 1e6:.1f} MB")

    import onnx

    onnx.checker.check_model(str(path))

    paths = [path]
    if args.fp16:
        p16 = OUT / f"{args.name}_fp16w.onnx"
        onnx.save(weights_to_fp16(onnx.load(str(path))), str(p16))
        onnx.checker.check_model(str(p16))
        print(f"wrote {p16.name}, {p16.stat().st_size / 1e6:.1f} MB")
        paths.append(p16)

    # 3. The NumPy pipeline around ONNX Runtime == the original model.
    for p in paths:
        run = ort_core(p)
        t = time.time()
        est = reference.separate_segment(seg, run)
        print(f"{p.name}: SNR vs original {snr(original, est):.1f} dB, one segment {time.time() - t:.1f} s")


if __name__ == "__main__":
    main()
