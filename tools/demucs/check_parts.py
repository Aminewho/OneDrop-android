"""
The split model (split.py) against the whole one, on one random segment.

    tools/.venv/Scripts/python tools/demucs/check_parts.py tools/out/htdemucs_6s_fp16w.onnx tools/out/htdemucs_6s_parts.json
"""

import json
import sys
from pathlib import Path

import numpy as np
import onnxruntime as ort

sys.path.insert(0, str(Path(__file__).resolve().parent))
import reference  # noqa: E402


def main():
    whole_path, parts_path = Path(sys.argv[1]), Path(sys.argv[2])
    seg = (0.1 * np.random.default_rng(0).standard_normal((2, reference.SEGMENT))).astype(np.float32)
    _, mag = reference.spec(seg)
    feeds = {"mix": seg[None], "mag": mag}
    opts = ort.SessionOptions()
    whole = ort.InferenceSession(str(whole_path), opts, providers=["CPUExecutionProvider"]).run(None, feeds)

    values = dict(feeds)
    for part in json.loads(parts_path.read_text()):
        sess = ort.InferenceSession(str(parts_path.parent / part["file"]), opts, providers=["CPUExecutionProvider"])
        values.update(zip(part["outputs"], sess.run(part["outputs"], {k: values[k] for k in part["inputs"]})))
    for name, ref in zip(("spec", "wave"), whole):
        print(f"{name}: shape {ref.shape}, max |parts - whole| = {np.abs(values[name] - ref).max():.2e}")


if __name__ == "__main__":
    main()
