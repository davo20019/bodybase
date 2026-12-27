import json
import sqlite3
import time
import uuid

from bodyreadout.glucose_history import DAY, HOUR, history, trend, usual

NOW = time.time_ns() // 1_000_000


def reading(home, at, value, when="fasting"):
    (home / "glucose").mkdir(exist_ok=True)
    (home / f"glucose/{at}.json").write_text(json.dumps({"kind": "glucose-v1", "at": at, "mg_dl": value, "when": when}))


def says(home):
    return history(home, home / "none.db", NOW)["readings"][-1]["says"]


def test_no_range_until_there_are_enough(tmp_path):
    for i in range(7):
        reading(tmp_path, NOW - (i + 1) * DAY, 95 + i)
    reading(tmp_path, NOW - HOUR, 150, "after_meal")
    assert says(tmp_path) == "7 more after-meal readings and you’ll see your usual range."
    assert history(tmp_path, tmp_path / "none.db", NOW)["usual"] == {}
    reading(tmp_path, NOW - 1000, 99)
    assert says(tmp_path) == "Within your usual fasting range, 96 to 100."


def test_low_and_very_high_are_never_called_usual(tmp_path):
    for i in range(12):
        reading(tmp_path, NOW - (i + 1) * DAY, 60)
    assert says(tmp_path) == "Under 70 mg/dL is considered low."
    reading(tmp_path, NOW - 1000, 251)
    assert says(tmp_path) == "Above 250 mg/dL is considered very high."


def test_unlabelled_is_not_compared(tmp_path):
    reading(tmp_path, NOW - 1000, 100, None)
    assert says(tmp_path).startswith("Not compared")


def test_one_odd_day_does_not_stretch_the_range():
    assert usual([100] * 11 + [220]) == [100, 100]
    assert usual([100] * 7) is None


def test_trend_needs_both_periods_and_ignores_meter_noise():
    def rows(late, early):
        return [{"at": NOW - (i + 1) * DAY, "mg_dl": late} for i in range(4)] + [{"at": NOW - (i + 15) * DAY, "mg_dl": early} for i in range(4)]
    assert trend(rows(100, 100)[:7], NOW) is None
    assert trend(rows(105, 100), NOW) == "Lately your fasting readings are about the same as two weeks ago: typically 105 now, 100 then."
    assert trend(rows(120, 100), NOW) == "Lately your fasting readings are higher than two weeks ago: typically 120 now, 100 then."
    assert "lower than" in trend(rows(90, 100), NOW)


def test_what_came_before(tmp_path):
    at = NOW - HOUR
    reading(tmp_path, at, 130, "after_meal")
    meal = tmp_path / "meals" / str(uuid.uuid4())
    meal.mkdir(parents=True)
    (meal / "meal.json").write_text(json.dumps({"at": at - 2 * HOUR, "note": "private words"}))
    (meal / "review.json").write_text(json.dumps({"food": "Example soup"}))
    (tmp_path / "health").mkdir()
    (tmp_path / "health/1-stage.json").write_text(json.dumps({"records": [[at - 11 * HOUR, "light", at - 3 * HOUR]]}))
    db = sqlite3.connect(tmp_path / "w.db")
    db.executescript("CREATE TABLE workouts(started_at, ended_at, kind); CREATE TABLE strength_sessions(started_at, ended_at);"
                     "CREATE TABLE sleep(started_at, ended_at)")
    db.execute("INSERT INTO workouts VALUES (?, ?, 'ride')", ((at - HOUR) / 1000, (at - HOUR / 2) / 1000))
    db.execute("INSERT INTO workouts VALUES (?, ?, 'walk')", ((at + HOUR / 2) / 1000, (at + HOUR) / 1000))
    db.commit()
    db.close()
    out = history(tmp_path, tmp_path / "w.db", NOW)
    before = out["readings"][0]["before"]
    assert [(b["what"], b.get("name")) for b in before] == [("meal", "Example soup"), ("workout", "ride"), ("sleep", None)]
    assert before[1]["minutes"] == 30
    assert "private words" not in json.dumps(out)


def test_nothing_yet(tmp_path):
    assert history(tmp_path, tmp_path / "none.db") == {"usual": {}, "trend": {}, "readings": []}
