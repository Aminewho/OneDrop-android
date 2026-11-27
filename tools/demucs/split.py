"""
Split the htdemucs core ONNX model into consecutive parts, each run in its own
ONNX Runtime session, to keep ORT's buffer reuse inside one part.

    tools/.venv/Scripts/python tools/demucs/split.py [--cuts /decoder.0/,/decoder.2/] [--measure]

Why: with buffer reuse on (ORT's default, and the only choice in its Java/C/C++
APIs), one segment peaks at ~2 GB, against ~0.6 GB with it off (memory.py).
Reuse can't reach across sessions. Each cut is the name prefix of the first
node of a part, in the exported (PyTorch) order; the tensors one part makes
and a later part reads become outputs and inputs (tools/out/htdemucs_partN.onnx,
and parts.json listing them in order).
"""

import argparse
import json
import os
import subprocess
import sys
from pathlib import Path

import numpy as np
import onnx
from onnx import shape_inference
from onnx.utils import Extractor

HERE = Path(__file__).resolve().parent
OUT = HERE.parent / "out"
sys.path.insert(0, str(HERE))
from export_htdemucs import weights_to_fp16  # noqa: E402


def split(model_path: Path, cuts: list[str]):
    model = onnx.load(str(model_path))
    inferred = shape_inference.infer_shapes(model)
    graph = inferred.graph
    nodes = list(graph.node)
    starts = [0]
    for prefix in cuts:
        starts.append(next(i for i, n in enumerate(nodes) if n.name.startswith(prefix)))
    starts.append(len(nodes))
    assert starts == sorted(starts), "cuts must be in graph order"

    produced_in = {}
    for part in range(len(starts) - 1):
        for n in nodes[starts[part]:starts[part + 1]]:
            for o in n.output:
                produced_in[o] = part
    inits = {i.name for i in graph.initializer}
    graph_inputs = [i.name for i in graph.input]
    graph_outputs = [o.name for o in graph.output]

    # Give every tensor a type so the extractor accepts it (shapes may be unknown).
    known = {v.name for v in graph.value_info} | set(graph_inputs) | set(graph_outputs)
    for name in produced_in:
        if name not in known:
            graph.value_info.append(onnx.helper.make_tensor_value_info(name, onnx.TensorProto.FLOAT, None))
    extractor = Extractor(inferred)

    parts = []
    for part in range(len(starts) - 1):
        span = nodes[starts[part]:starts[part + 1]]
        made_here = {o for n in span for o in n.output}
        inputs = []
        for n in span:
            for i in n.input:
                if i and i not in inits and i not in made_here and i not in inputs:
                    inputs.append(i)
        later = {i for n in nodes[starts[part + 1]:] for i in n.input}
        outputs = [o for n in span for o in n.output if o in later or o in graph_outputs]
        sub = weights_to_fp16(extractor.extract_model(inputs, outputs))
        path = OUT / f"{model_path.stem}_part{part}.onnx"  # htdemucs_part0.onnx, htdemucs_6s_part0.onnx...
        onnx.save(sub, str(path))
        parts.append({"file": path.name, "inputs": inputs, "outputs": outputs})
        print(f"part {part}: {len(span)} nodes, {len(inputs)} inputs, {len(outputs)} outputs, {path.stat().st_size / 1e6:.1f} MB")
    listing = "parts.json" if model_path.stem == "htdemucs" else f"{model_path.stem}_parts.json"
    (OUT / listing).write_text(json.dumps(parts, indent=1))
    return parts


def load_parts(parts, opts):
    import onnxruntime as ort

    return [ort.InferenceSession(str(OUT / p["file"]), opts, providers=["CPUExecutionProvider"]) for p in parts]


def run_parts(parts, sessions, feeds):
    values = dict(feeds)
    for p, sess in zip(parts, sessions):
        outs = sess.run(p["outputs"], {k: values[k] for k in p["inputs"]})
        values.update(zip(p["outputs"], outs))
        for k in p["inputs"]:  # what no later part needs
            if k not in ("spec", "wave") and not any(k in q["inputs"] for q in parts[parts.index(p) + 1:]):
                values.pop(k, None)
    return values["spec"], values["wave"]


def measure_child(kind):
    import time

    import onnxruntime as ort

    import reference
    from memory import peak_mb

    opts = ort.SessionOptions()
    opts.enable_mem_pattern = False
    opts.enable_cpu_mem_arena = os.environ.get("ARENA", "1") == "1"
    seg = (0.1 * np.random.default_rng(0).standard_normal((2, reference.SEGMENT))).astype(np.float32)
    _, mag = reference.spec(seg)
    feeds = {"mix": seg[None], "mag": mag}
    before = peak_mb()
    t = time.perf_counter()
    if kind == "whole":
        sess = ort.InferenceSession(str(OUT / "htdemucs_fp16w.onnx"), opts, providers=["CPUExecutionProvider"])
        spec, wave = sess.run(None, feeds)
    else:
        parts = json.loads((OUT / "parts.json").read_text())
        spec, wave = run_parts(parts, load_parts(parts, opts), feeds)
    took = time.perf_counter() - t
    np.save(OUT / f"split_{kind}_spec.npy", spec)
    arena = "on" if opts.enable_cpu_mem_arena else "off"
    print(f"{kind:6s} (reuse on, arena {arena}): peak {peak_mb():5.0f} MB (process start {before:.0f}), {took:.1f} s incl. loading")


def bench(runs=4):
    import time

    import onnxruntime as ort

    import reference

    seg = (0.1 * np.random.default_rng(0).standard_normal((2, reference.SEGMENT))).astype(np.float32)
    _, mag = reference.spec(seg)
    feeds = {"mix": seg[None], "mag": mag}
    opts = ort.SessionOptions()
    opts.enable_mem_pattern = False
    opts.enable_cpu_mem_arena = False
    whole = ort.InferenceSession(str(OUT / "htdemucs_fp16w.onnx"), opts, providers=["CPUExecutionProvider"])
    parts = json.loads((OUT / "parts.json").read_text())
    sessions = load_parts(parts, opts)
    # Threads that spin waiting for work: one session's idle pool would compete with the next one's.
    quiet = ort.SessionOptions()
    quiet.enable_mem_pattern = False
    quiet.enable_cpu_mem_arena = False
    quiet.add_session_config_entry("session.intra_op.allow_spinning", "0")
    quiet_sessions = load_parts(parts, quiet)
    variants = {
        "whole": lambda: whole.run(None, feeds),
        f"{len(parts)} parts": lambda: run_parts(parts, sessions, feeds),
        f"{len(parts)} parts, no spinning": lambda: run_parts(parts, quiet_sessions, feeds),
    }
    for f in variants.values():
        f()  # warm-up
    times = {k: [] for k in variants}
    for _ in range(runs):  # interleaved, so heat and turbo affect both alike
        for k, f in variants.items():
            t = time.perf_counter()
            f()
            times[k].append(time.perf_counter() - t)
    for k, v in times.items():
        print(f"{k:24s} median {np.median(v):.2f} s/segment {[round(x, 2) for x in v]}")


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "--child":
        measure_child(sys.argv[2])
        return
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default=str(OUT / "htdemucs.onnx"), help="the float32 export (weights go float16 per part)")
    ap.add_argument("--cuts", default="/decoder.0/")
    ap.add_argument("--measure", action="store_true", help="peak memory, whole vs parts (one process each)")
    ap.add_argument("--bench", action="store_true", help="run time, whole vs parts, sessions loaded first")
    args = ap.parse_args()
    split(Path(args.model), [c for c in args.cuts.split(",") if c])
    if args.bench:
        bench()
    if args.measure:
        for kind in ("whole", "parts"):
            subprocess.run([sys.executable, __file__, "--child", kind], check=True)
        a, b = np.load(OUT / "split_whole_spec.npy"), np.load(OUT / "split_parts_spec.npy")
        print(f"parts vs whole: max difference {np.abs(a - b).max():.2e}")


if __name__ == "__main__":
    main()
