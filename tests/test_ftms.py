import pytest

from workout_tracker import fitshow, ftms


def test_bike_packet():
    v = ftms.decode_bike(bytes.fromhex("64000000000014000000"))
    assert (v["speed_kmh"], v["cadence_rpm"], v["resistance_raw"], v["power_w"]) == (0, 0, 20, 0)


def test_fields_follow_flags_not_positions():
    # flags: speed absent (bit 0 set), only power present (bit 6)
    assert ftms.decode_bike(bytes.fromhex("41003200")) == {"flags": 0x41, "power_w": 50}


def test_truncated_packet_is_rejected():
    with pytest.raises(ValueError):
        ftms.decode_bike(bytes.fromhex("6400000000"))


def test_unknown_flag_is_rejected():
    with pytest.raises(ValueError):
        ftms.decode_treadmill(bytes.fromhex("2100000000"))


def test_steps_need_a_valid_checksum():
    good = bytes.fromhex("0251030f0024000a000a004d0000003403")
    assert fitshow.steps(good) == 77
    assert fitshow.steps(good[:-2] + b"\x00\x03") is None
    assert fitshow.steps(b"\x02\x51\x00\x51\x03") is None
