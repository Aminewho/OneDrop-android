"""
Peak memory of one htdemucs segment in ONNX Runtime, with its memory options.

    tools/.venv/Scripts/python tools/demucs/memory.py

Each configuration runs in its own process (peak memory only grows), on
Windows (the peak working set) or Linux/Android-like systems (VmHWM).
"""

import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent

CONFIGS = {
    "default": {},
    "no arena": {"arena": False},
    "no arena, no mem pattern": {"arena": False, "pattern": False},
    "no arena, no mem pattern, 1 thread": {"arena": False, "pattern": False, "threads": 1},
    "no arena, no mem pattern, no prepacking": {"arena": False, "pattern": False, "prepack": False},
    "lean + priority order": {"arena": False, "pattern": False, "order": "PRIORITY_BASED"},
    "lean + memory-efficient order": {"arena": False, "pattern": False, "order": "MEMORY_EFFICIENT"},
    "lean + optimizations: extended": {"arena": False, "pattern": False, "opt": "ORT_ENABLE_EXTENDED"},
    "lean + optimizations: basic": {"arena": False, "pattern": False, "opt": "ORT_ENABLE_BASIC"},
    "lean + no optimizations": {"arena": False, "pattern": False, "opt": "ORT_DISABLE_ALL"},
    "arena, same-as-requested, no mem pattern": {"arena": "same", "pattern": False},
    "lean + no buffer reuse": {"arena": False, "pattern": False, "reuse": False},
    "arena + no buffer reuse": {"pattern": False, "reuse": False},
}


def peak_mb():
    if sys.platform == "win32":
        import ctypes
        from ctypes import wintypes

        class PMC(ctypes.Structure):
            _fields_ = [("cb", wintypes.DWORD), ("PageFaultCount", wintypes.DWORD)] + [
                (n, ctypes.c_size_t) for n in (
                    "PeakWorkingSetSize", "WorkingSetSize", "QuotaPeakPagedPoolUsage", "QuotaPagedPoolUsage",
                    "QuotaPeakNonPagedPoolUsage", "QuotaNonPagedPoolUsage", "PagefileUsage", "PeakPagefileUsage")]

        k32 = ctypes.WinDLL("kernel32", use_last_error=True)
        k32.GetCurrentProcess.restype = wintypes.HANDLE
        k32.K32GetProcessMemoryInfo.argtypes = [wintypes.HANDLE, ctypes.POINTER(PMC), wintypes.DWORD]
        k32.K32GetProcessMemoryInfo.restype = wintypes.BOOL
        pmc = PMC()
        pmc.cb = ctypes.sizeof(PMC)
        if not k32.K32GetProcessMemoryInfo(k32.GetCurrentProcess(), ctypes.byref(pmc), pmc.cb):
            raise OSError(ctypes.get_last_error())
        return pmc.PeakWorkingSetSize / 2**20
    for line in open("/proc/self/status"):
        if line.startswith("VmHWM:"):
            return int(line.split()[1]) / 1024


def child(name):
    import numpy as np
    import onnxruntime as ort

    sys.path.insert(0, str(HERE))
    import reference

    cfg = CONFIGS[name]
    base = peak_mb()
    opts = ort.SessionOptions()
    opts.enable_cpu_mem_arena = cfg.get("arena", True) is not False
    if cfg.get("arena") == "same":
        # An arena that grows by exactly what is asked and reuses freed blocks (best fit).
        arena = ort.OrtArenaCfg({"arena_extend_strategy": 1})
        ort.create_and_register_allocator(ort.OrtMemoryInfo("Cpu", ort.OrtAllocatorType.ORT_ARENA_ALLOCATOR, 0, ort.OrtMemType.DEFAULT), arena)
        opts.add_session_config_entry("session.use_env_allocators", "1")
    opts.enable_mem_pattern = cfg.get("pattern", True)
    if "threads" in cfg:
        opts.intra_op_num_threads = cfg["threads"]
    if not cfg.get("reuse", True):
        opts.enable_mem_reuse = False
    if "order" in cfg:
        opts.execution_order = getattr(ort.ExecutionOrder, cfg["order"])
    if "opt" in cfg:
        opts.graph_optimization_level = getattr(ort.GraphOptimizationLevel, cfg["opt"])
    if not cfg.get("prepack", True):
        opts.add_session_config_entry("session.disable_prepacking", "1")
    sess = ort.InferenceSession(str(HERE.parent / "out" / "htdemucs_fp16w.onnx"), opts, providers=["CPUExecutionProvider"])
    loaded = peak_mb()
    seg = (0.1 * np.random.default_rng(0).standard_normal((2, reference.SEGMENT))).astype(np.float32)
    _, mag = reference.spec(seg)
    import time
    sess.run(None, {"mix": seg[None], "mag": mag})
    t = time.perf_counter()
    sess.run(None, {"mix": seg[None], "mag": mag})
    took = time.perf_counter() - t
    print(f"{name:42s} {took:4.1f} s/segment, before {base:5.0f} MB, model loaded {loaded:5.0f} MB, peak while running {peak_mb():5.0f} MB")


def main():
    if len(sys.argv) > 1:
        child(sys.argv[1])
        return
    for name in CONFIGS:
        r = subprocess.run([sys.executable, __file__, name])
        if r.returncode:
            print(f"{name:42s} failed ({r.returncode})")


if __name__ == "__main__":
    main()
