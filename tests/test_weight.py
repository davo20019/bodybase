import json
from datetime import datetime, timedelta

import pytest

from workout_tracker import weight


def save(folder, when, name=None, **fields):
    folder.mkdir(exist_ok=True)
    ms = int(when.timestamp() * 1000)
    (folder / f"{name or ms}.json").write_text(json.dumps({"kind": "weight-v1", "at": ms, "kg": 80.0} | fields))


def test_first_weigh_in_of_the_day_counts(tmp_path):
    day = (datetime.now() - timedelta(days=8)).replace(hour=7, minute=0, second=0, microsecond=0)
    save(tmp_path / "w", day, kg=80.0)
    save(tmp_path / "w", day.replace(hour=20), kg=81.5)
    save(tmp_path / "w", day + timedelta(days=7), kg=79.0)
    r = weight.report(folder=tmp_path / "w")
    assert [d["kg"] for d in r["weigh_ins"]] == [79.0, 80.0] and r["latest"]["lb"] == 174.2 and r["change_lb"] == -2.2


@pytest.mark.parametrize("wrong", [{"kg": 0}, {"kg": 1000}, {"kg": "80"}, {"kg": True}, {"kind": "other"}, {"at": 1}])
def test_impossible_readings_are_counted_not_used(tmp_path, wrong):
    save(tmp_path / "w", datetime.now(), **wrong)
    assert weight.readings(tmp_path / "w") == ([], 1)


def test_no_scale_yet(tmp_path):
    assert weight.report(folder=tmp_path / "none")["latest"] is None
