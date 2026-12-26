from conftest import bike_frame
from workout_tracker import renpho

FRAME = bike_frame(12345, 64000, 0)


def test_decodes_lifetime_counters():
    v = renpho.decode(FRAME)
    assert (v["machine_distance_m"], v["machine_kcal"], v["power_w"]) == (12345, 64, 0)


def test_corrupt_or_foreign_frames_are_ignored():
    assert renpho.decode(FRAME[:5] + b"\x01" + FRAME[6:]) is None
    assert renpho.decode(b"") is None and renpho.decode(b"\x01\x02\xc0") is None
