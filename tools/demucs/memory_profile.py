"""
Where in htdemucs memory peaks: samples the process's memory every 2 ms during
one segment and lines the samples up with ONNX Runtime's per-node profile.

    tools/.venv/Scripts/python tools/demucs/memory_profile.py

Windows only (working set); the phone's own numbers come from the app.
"""

import json
import sys
import threading
import time
from pathlib import Path

import numpy as np
import onnxruntime as ort

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import reference  # noqa: E402
from memory import peak_mb  # noqa: E402


def working_set_mb():
    import ctypes
    from ctypes import wintypes

    class PMC(ctypes.Structure):
        _fields_ = [("cb", wintypes.DWORD), ("PageFaultCount", wintypes.DWORD)] + [
            (n, ctypes.c_size_t) for n in (
                "PeakWorkingSetSize", "WorkingSetSize", "QuotaPeakPagedPoolUsage", "QuotaPagedPoolUsage",
                "QuotaPeakNonPagedPoolUsage", "QuotaNonPagedPoolUsage", "PagefileUsage", "PeakPagefileUsage")]

    k32 = ctypes.WinDLL("kernel32")
    k32.GetCurrentProcess.restype = wintypes.HANDLE
    k32.K32GetProcessMemoryInfo.argtypes = [wintypes.HANDLE, ctypes.POINTER(PMC), wintypes.DWORD]
    pmc = PMC()
    pmc.cb = ctypes.sizeof(PMC)
    k32.K32GetProcessMemoryInfo(k32.GetCurrentProcess(), ctypes.byref(pmc), pmc.cb)
    return pmc.WorkingSetSize / 2**20


def main():
    opts = ort.SessionOptions()
    opts.enable_cpu_mem_arena = False
    opts.enable_mem_pattern = False
    opts.enable_profiling = True
    opts.profile_file_prefix = str(HERE.parent / "out" / "profile")
    sess = ort.InferenceSession(str(HERE.parent / "out" / "htdemucs_fp16w.onnx"), opts, providers=["CPUExecutionProvider"])
    seg = (0.1 * np.random.default_rng(0).standard_normal((2, reference.SEGMENT))).astype(np.float32)
    _, mag = reference.spec(seg)
    feeds = {"mix": seg[None], "mag": mag}
    sess.run(None, feeds)  # warm-up
    print(f"after load + warm-up: working set {working_set_mb():.0f} MB, peak so far {peak_mb():.0f} MB")

    samples = []
    stop = threading.Event()

    def sample():
        while not stop.is_set():
            samples.append((time.perf_counter(), working_set_mb()))
            time.sleep(0.002)

    th = threading.Thread(target=sample)
    th.start()
    t0 = time.perf_counter()
    sess.run(None, feeds)
    stop.set()
    th.join()
    profile = json.load(open(sess.end_profiling()))

    runs = [e for e in profile if e.get("name") == "model_run"]
    run_ts = runs[-1]["ts"]  # µs, profiler clock
    nodes = [e for e in profile if e.get("cat") == "Node" and e["ts"] >= run_ts and e.get("name", "").endswith("_kernel_time")]

    def node_at(t):
        us = run_ts + (t - t0) * 1e6
        for e in nodes:
            if e["ts"] <= us <= e["ts"] + e["dur"]:
                return e["name"].removesuffix("_kernel_time"), e["args"].get("op_name")
        return "-", "-"

    base = samples[0][1]
    t_peak, m_peak = max(samples, key=lambda s: s[1])
    print(f"during the run: start {base:.0f} MB, peak {m_peak:.0f} MB at {t_peak - t0:.2f} s, in {node_at(t_peak)}")
    # The memory curve, coarsely, with the node running at each point.
    step = max(1, len(samples) // 40)
    for t, m in samples[::step]:
        name, op = node_at(t)
        print(f"  {t - t0:5.2f} s {m:6.0f} MB {'#' * int((m - base) / 25):60s} {op} {name[:60]}")

    # Which nodes the memory grows (and shrinks) in: each change between two
    # samples goes to the node running at the second one.
    from collections import Counter
    grow, shrink, by_op = Counter(), Counter(), Counter()
    for (t1, m1), (t2, m2) in zip(samples, samples[1:]):
        name, op = node_at(t2)
        if m2 > m1:
            grow[name] += m2 - m1
            by_op[op] += m2 - m1
        else:
            shrink[name] += m1 - m2
    print("memory grows most in (op type):", [(k, round(v)) for k, v in by_op.most_common(8)])
    print("memory grows most in (node):")
    for name, mb in grow.most_common(12):
        print(f"  +{mb:6.0f} MB  {name[:90]}")
    print("memory shrinks most in (node):")
    for name, mb in shrink.most_common(6):
        print(f"  -{mb:6.0f} MB  {name[:90]}")


if __name__ == "__main__":
    main()
