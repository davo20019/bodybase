import json
from datetime import datetime, timedelta

import pytest

from workout_tracker import glucose


def save(folder, name, ago, **fields):
    folder.mkdir(exist_ok=True)
    at = int((datetime.now().replace(microsecond=0) - timedelta(hours=ago)).timestamp() * 1000)
    (folder / f"{name}.json").write_text(json.dumps({"kind": "glucose-v1", "at": at, "mg_dl": 100, "when": None} | fields))


def test_fasting_is_kept_apart_from_meals(tmp_path):
    save(tmp_path / "g", "a", 30, mg_dl=100, when="fasting")
    save(tmp_path / "g", "b", 6, mg_dl=110, when="fasting")
    save(tmp_path / "g", "c", 2, mg_dl=150, when="after_meal")
    save(tmp_path / "g", "d", 1, mg_dl=120)
    r = glucose.report(folder=tmp_path / "g")
    assert r["fasting"] == {"average": 105, "lowest": 100, "highest": 110, "readings": 2}
    assert r["after_meal"]["average"] == 150 and r["not_labelled"]["readings"] == 1 and r["bedtime"] is None
    assert [d["mg_dl"] for d in r["readings"]] == [120, 150, 110, 100]


@pytest.mark.parametrize("names", ["ab", "ba"])
def test_repeat_keeps_the_label(tmp_path, names):
    at = int(datetime.now().timestamp() * 1000) - 3_600_000
    save(tmp_path / "g", names[0], 1, at=at, when="fasting")
    save(tmp_path / "g", names[1], 1, at=at)
    rows, bad = glucose.readings(tmp_path / "g")
    assert len(rows) == 1 and rows[0]["when"] == "fasting" and bad == 0


@pytest.mark.parametrize("wrong", [{"mg_dl": 5.8}, {"mg_dl": 0}, {"mg_dl": True}, {"when": "lunch"}, {"kind": "other"}, {"at": 1}])
def test_impossible_readings_are_counted_not_used(tmp_path, wrong):
    save(tmp_path / "g", "a", 1, **wrong)
    assert glucose.readings(tmp_path / "g") == ([], 1)


def test_no_meter_yet(tmp_path):
    assert glucose.report(folder=tmp_path / "none")["readings"] == []
