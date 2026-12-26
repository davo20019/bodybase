import json
from pathlib import Path

from workout_tracker import renpho

RECORDING = Path(__file__).parent / "fixtures/bike.jsonl"
FRAME = bytes.fromhex(next(json.loads(line)["hex"] for line in RECORDING.open() if "00000004-" in line))


def test_decodes_lifetime_counters():
    v = renpho.decode(FRAME)
    assert (v["machine_distance_m"], v["machine_kcal"], v["power_w"]) == (500_000, 9000, 0)


def test_corrupt_or_foreign_frames_are_ignored():
    assert renpho.decode(FRAME[:5] + b"\x01" + FRAME[6:]) is None
    assert renpho.decode(b"") is None and renpho.decode(b"\x01\x02\xc0") is None
