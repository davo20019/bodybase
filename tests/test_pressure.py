import json
import time
from datetime import datetime, timedelta

import pytest

from workout_tracker import pressure


def save(folder, when, top, bottom, name=None, **extra):
    folder.mkdir(exist_ok=True)
    ms = int(when.timestamp() * 1000)
    (folder / f"{name or ms}.json").write_text(json.dumps({"kind": "pressure-v1", "at": ms, "systolic": top, "diastolic": bottom, "pulse": 60} | extra))


def test_two_in_a_row_are_one_sitting(tmp_path):
    day = (datetime.now() - timedelta(days=1)).replace(hour=8, minute=0, second=0, microsecond=0)
    save(tmp_path / "p", day, 130, 80)
    save(tmp_path / "p", day + timedelta(minutes=1), 120, 76, irregular=True)
    save(tmp_path / "p", day.replace(hour=20), 140, 90, pulse=None)
    r = pressure.report(folder=tmp_path / "p")
    assert r["morning"] == {"systolic": 125, "diastolic": 78, "sittings": 1} and r["evening"]["systolic"] == 140
    assert r["average"]["sittings"] == 2 and r["sittings"][0]["pulse"] is None
    assert r["sittings"][1]["irregular_flagged"] and r["sittings"][1]["highest"] == "130/80"


def test_same_reading_sent_twice_counts_once(tmp_path):
    now = datetime.now() - timedelta(hours=1)
    save(tmp_path / "p", now, 120, 80, name="a")
    save(tmp_path / "p", now, 120, 80, name="b")
    assert len(pressure.readings(tmp_path / "p")[0]) == 1


@pytest.mark.parametrize("bad", [{"systolic": 0}, {"systolic": 70, "diastolic": 80}, {"diastolic": 80.5}, {"kind": "other"}, {"pulse": 0}, {"at": int(time.time())}])
def test_impossible_readings_are_counted_not_used(tmp_path, bad):
    save(tmp_path / "p", datetime.now(), 120, 80, **bad)
    assert pressure.readings(tmp_path / "p") == ([], 1)


def test_no_cuff_yet(tmp_path):
    assert pressure.report(folder=tmp_path / "none")["average"] is None
