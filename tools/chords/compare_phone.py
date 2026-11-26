"""
The phone's chords (native-test's `chords_test run ... chords.txt`: first frame, end frame, label
per line; or `chords_test json`'s JSON) against the desktop's (golden.py's fresh lv_chordia run and
the database).

    tools/.venv/Scripts/python tools/chords/compare_phone.py <chords.txt | chords.json> <videoId>
"""

import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import reference  # noqa: E402

GOLDEN = HERE.parent / "out" / "chords" / "golden"


def read_phone(path):
    delta = reference.HOP / reference.SR
    out = []
    for line in Path(path).read_text().splitlines():
        first, end, label = line.split(" ", 2)
        out.append({"start_time": float(f"{int(first) * delta:.2f}"), "end_time": float(f"{int(end) * delta:.2f}"),
                    "chord": label})
    return out


def main():
    # A .json file is chordsJson()'s output (chords_test json); it must parse to the desktop's list exactly.
    phone = json.loads(Path(sys.argv[1]).read_text()) if sys.argv[1].endswith(".json") else read_phone(sys.argv[1])
    g = GOLDEN / sys.argv[2]
    for name, theirs in (("fresh lv_chordia", json.loads((g / "chords_lv.json").read_text())),
                         ("the desktop's database", json.loads((g / "chords_db.json").read_text()).get("chords") or [])):
        same = reference.agreement(phone, theirs)
        print(f"{sys.argv[2]} vs {name}: {'identical' if phone == theirs else f'{100 * same:.2f} % of the time the same'}"
              f" ({len(phone)} / {len(theirs)} segments)")


if __name__ == "__main__":
    main()
