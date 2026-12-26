import json

import pytest
from test_watch import ID, part

from workout_tracker import night, ring


def recording(rows, mark=ring.MARK, count=None):
    t = bytearray(48)
    t[4:8], t[12:14], t[34:38], t[39:41] = mark, (len(rows) if count is None else count).to_bytes(2, "little"), bytes([96, 84, 3, 2]), (12).to_bytes(2, "little")
    return bytes.fromhex("01030000000000000400") + b"".join(bytes(r) for r in rows) + bytes(t)


def test_bad_seconds_are_none_not_zero():
    r = ring.parse(recording([(97, 60, 0), (0, 0, 0), (97, 255, 0), (80, 60, 1)]), "20270115080000.bin")
    assert r["rows"] == [(97, 60), (None, None), (97, None), (None, None)]
    assert r["ring_summary"] == {"average": 96, "lowest": 84, "drops_3_points": 3, "drops_4_points": 2, "seconds_below_90": 12}


@pytest.mark.parametrize("blob, name", [(b"", "20270115080000.bin"), (recording([(97, 60, 0)], mark=b"0000"), "20270115080000.bin"),
                                        (recording([(97, 60, 0)], count=9), "20270115080000.bin"), (recording([(97, 60, 0)]), "night.bin")])
def test_unfinished_or_strange_files_are_refused(blob, name):
    with pytest.raises(ValueError):
        ring.parse(blob, name)


def test_ring_joins_the_night(tmp_path, monkeypatch):
    from datetime import datetime
    monkeypatch.setenv("WORKOUT_TRACKER_HOME", str(tmp_path / "home"))
    part(tmp_path / "sessions", 0, [f"{t * 1_000_000_000} 0 3 60.0" for t in range(4000)])
    name = datetime.fromtimestamp(1_800_000_000).strftime("%Y%m%d%H%M%S")
    (tmp_path / "ring").mkdir()
    (tmp_path / "ring" / f"{name}.bin").write_bytes(recording([(85 if 1000 <= t < 1030 else 97, 60, 0) for t in range(3900)]))
    (tmp_path / "ring" / "20270101000000.bin").write_bytes(b"broken")
    [n] = night.nights(base=tmp_path / "sessions")
    assert n["ring"]["lowest"] == 85 and [d["seconds"] for d in n["ring"]["drops_below_90"]] == [30]
    assert len(n["ring"]["problems"]) == 1 and json.dumps(n) and "ring: lowest oxygen: 85%" in night.text([n])
