"""
Time one htdemucs segment (7.8 s of audio) with PyTorch and ONNX Runtime.

    tools/.venv/Scripts/python tools/demucs/bench.py [--threads N] [--runs 3]

A song of D seconds needs about D / 7.02 segments (overlap 0.1).
"""

import argparse
import sys
import time
from pathlib import Path

import numpy as np
import torch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import reference  # noqa: E402
from export_htdemucs import OUT, load_model, ort_core, torch_core  # noqa: E402
from htdemucs_core import HTDemucsCore  # noqa: E402


def bench(name, run, seg, runs):
    _, mag = reference.spec(seg)
    run(seg[None], mag)  # warm-up
    times = []
    for _ in range(runs):
        t = time.perf_counter()
        run(seg[None], mag)
        times.append(time.perf_counter() - t)
    best = min(times)
    print(f"{name:28s} core {best:.2f} s/segment -> 4-min song ~{best * 240 / 7.02 / 60:.1f} min")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--threads", type=int, default=0)
    ap.add_argument("--runs", type=int, default=3)
    args = ap.parse_args()
    if args.threads:
        torch.set_num_threads(args.threads)

    seg = (0.1 * np.random.default_rng(0).standard_normal((2, reference.SEGMENT))).astype(np.float32)
    t = time.perf_counter()
    reference.spec(seg)
    print(f"NumPy spectrogram: {time.perf_counter() - t:.2f} s (C++ will be far faster)")

    _, model = load_model()
    bench(f"PyTorch ({torch.get_num_threads()} threads)", torch_core(HTDemucsCore(model).eval()), seg, args.runs)
    for name in ("htdemucs.onnx", "htdemucs_fp16w.onnx"):
        p = OUT / name
        if p.exists():
            bench(f"ORT {name}", ort_core(p, args.threads), seg, args.runs)


if __name__ == "__main__":
    main()
