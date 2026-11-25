"""
Which tensors are alive when htdemucs' memory peaks in ONNX Runtime.

    tools/.venv/Scripts/python tools/demucs/liveness.py [model.onnx]

Runs one segment with profiling, takes the order ORT ran the nodes in and their
output sizes, and the graph ORT ran (saved after its optimizations) for who
reads what; a tensor is alive from its node until its last reader. Prints the
peak and the biggest tensors alive then.
"""

import json
import sys
from collections import defaultdict
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort

HERE = Path(__file__).resolve().parent
OUT = HERE.parent / "out"
sys.path.insert(0, str(HERE))
import reference  # noqa: E402


def main():
    model = Path(sys.argv[1]) if len(sys.argv) > 1 else OUT / "htdemucs_fp16w.onnx"
    opts = ort.SessionOptions()
    opts.enable_cpu_mem_arena = False
    opts.enable_mem_pattern = False
    opts.enable_profiling = True
    opts.profile_file_prefix = str(OUT / "liveness")
    opts.optimized_model_filepath = str(OUT / "optimized.onnx")
    sess = ort.InferenceSession(str(model), opts, providers=["CPUExecutionProvider"])
    seg = (0.1 * np.random.default_rng(0).standard_normal((2, reference.SEGMENT))).astype(np.float32)
    _, mag = reference.spec(seg)
    sess.run(None, {"mix": seg[None], "mag": mag})
    events = json.load(open(sess.end_profiling()))

    graph = onnx.load(str(OUT / "optimized.onnx"), load_external_data=False).graph
    outputs_of = {n.name: list(n.output) for n in graph.node}
    readers = defaultdict(list)
    for n in graph.node:
        for i in n.input:
            readers[i].append(n.name)
    graph_outputs = {o.name for o in graph.output}

    run = [e for e in events if e.get("cat") == "Node" and e["name"].endswith("_kernel_time")]
    order = [e["name"].removesuffix("_kernel_time") for e in run]
    position = {name: i for i, name in enumerate(order)}
    out_mb = {}
    for e in run:
        name = e["name"].removesuffix("_kernel_time")
        shapes = e["args"].get("output_type_shape", [])
        sizes = []
        for s in shapes:
            (dtype, dims), = s.items()
            sizes.append(int(np.prod(dims)) * (2 if dtype == "float16" else 8 if dtype == "int64" else 4) / 2**20)
        for o, mb in zip(outputs_of.get(name, []), sizes):
            out_mb[o] = (mb, name)

    end = {}
    for t, (mb, producer) in out_mb.items():
        last = max((position[r] for r in readers.get(t, []) if r in position), default=position[producer])
        end[t] = len(order) if t in graph_outputs else last
    live_at = np.zeros(len(order))
    for t, (mb, producer) in out_mb.items():
        live_at[position[producer]:end[t] + 1] += mb
    peak = int(np.argmax(live_at))
    print(f"{len(order)} nodes run; peak of live tensors {live_at[peak]:.0f} MB at node {peak}: {order[peak]}")
    alive = [(mb, t, producer, end[t]) for t, (mb, producer) in out_mb.items()
             if position[producer] <= peak <= end[t]]
    alive.sort(reverse=True)
    for mb, t, producer, e in alive[:15]:
        print(f"  {mb:7.1f} MB  made at node {position[producer]:4d}, last read at {e:4d}: {t[:70]}")
    step = max(1, len(order) // 30)
    for i in range(0, len(order), step):
        print(f"  node {i:5d} {live_at[i]:6.0f} MB {'#' * int(live_at[i] / 25):60s} {order[i][:50]}")


if __name__ == "__main__":
    main()
