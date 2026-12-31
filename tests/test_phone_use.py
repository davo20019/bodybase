import json
from datetime import datetime, timedelta

import pytest

from bodyreadout import phone_use

MIN = 60_000


def ms(t):
    return int(t.timestamp() * 1000)


def midnight(ago):
    return datetime.combine(datetime.now().date() - timedelta(days=ago), datetime.min.time())


def day(ago, uses=(), until=None, **fields):
    a, b = ms(midnight(ago)), ms(midnight(ago - 1))
    return {"kind": "phone-use-v1", "day": midnight(ago).date().isoformat(), "start": a, "end": b, "until": until or b, "unlocks": 3,
            "apps": [["org.example.video", "Video"], ["org.example.chat", "Chat"]], "uses": [[i, a + x * MIN, a + y * MIN] for i, x, y in uses]} | fields


def report(home):
    return phone_use.report(home=home, db_path=home / "none.db")


def test_days_and_the_hour_before_measured_sleep(tmp_path):
    phone_use.save(tmp_path, day(3, [(1, 600, 610), (0, 1370, 1410)]))  # video 22:50 to 23:30
    phone_use.save(tmp_path, day(2, [(1, 120, 125), (0, 700, 730)]))  # chat 02:00 to 02:05
    (tmp_path / "health").mkdir()
    a, b = ms(midnight(3)) + 1390 * MIN, ms(midnight(2)) + 400 * MIN  # 23:10 to 06:40
    (tmp_path / "health/1-stage.json").write_text(json.dumps({"records": [[a - 5 * MIN, "awake", a], [a, "light", b]]}))
    r = report(tmp_path)
    assert [d["minutes"] for d in r["by_day"]] == [35, 50] and r["average_minutes"] == 42
    assert r["by_day"][1]["apps"] == [{"app": "Video", "minutes": 40}, {"app": "Chat", "minutes": 10}]
    night, = r["by_night"]
    assert night["hour_before_sleep_minutes"] == 20 and night["hour_before_sleep_apps"] == [{"app": "Video", "minutes": 20}]
    assert night["during_sleep_minutes"] == 25


def test_no_sleep_record_means_no_night(tmp_path):
    phone_use.save(tmp_path, day(2, [(0, 1370, 1410)]))
    assert report(tmp_path)["by_night"] == []


def test_uncovered_time_is_unknown_not_zero(tmp_path):
    phone_use.save(tmp_path, day(1, [(0, 600, 610)]))
    (tmp_path / "health").mkdir()
    a = ms(midnight(1)) + 20 * MIN
    (tmp_path / "health/1-stage.json").write_text(json.dumps({"records": [[a, "deep", a + 400 * MIN]]}))
    night, = report(tmp_path)["by_night"]
    assert night["hour_before_sleep_minutes"] is None and night["during_sleep_minutes"] == 0


def test_a_fuller_day_replaces_but_a_late_retry_does_not(tmp_path):
    part = ms(midnight(1)) + 700 * MIN
    phone_use.save(tmp_path, day(1, [(0, 600, 610)], until=part))
    assert not report(tmp_path)["by_day"][0]["whole_day"]
    phone_use.save(tmp_path, day(1, [(0, 600, 610), (1, 800, 805)]))
    phone_use.save(tmp_path, day(1, [(0, 600, 610)], until=part))
    assert report(tmp_path)["by_day"][0]["minutes"] == 15


def test_hiding_an_app_removes_its_name_and_keeps_its_time(tmp_path):
    phone_use.save(tmp_path, day(1, [(0, 600, 610), (1, 800, 805)]))
    phone_use.save(tmp_path, {"kind": "phone-use-forget-v1", "packages": ["org.example.video"]})
    text = (tmp_path / "phone-use" / f"{midnight(1).date()}.json").read_text()
    assert "video" not in text.lower()
    assert report(tmp_path)["by_day"][0]["apps"] == [{"app": "Hidden apps", "minutes": 10}, {"app": "Chat", "minutes": 5}]
    phone_use.save(tmp_path, {"kind": "phone-use-forget-v1", "packages": None})
    assert list((tmp_path / "phone-use").iterdir()) == []


@pytest.mark.parametrize("bad", [{"day": "../../x"}, {"day": "2026-1-1"}, {"unlocks": -1}, {"unlocks": True}, {"extra": 1}, {"end": 5},
                                 {"uses": [[2, 0, 1]]}, {"apps": [["a/b", "x"]]}, {"apps": [["a", ""]]}, {"apps": [["a", "x\n"]]}])
def test_bad_days_are_refused(tmp_path, bad):
    with pytest.raises(ValueError):
        phone_use.save(tmp_path, day(1) | bad)
    assert not (tmp_path / "phone-use").exists()


def test_overlapping_use_is_refused(tmp_path):
    with pytest.raises(ValueError):
        phone_use.save(tmp_path, day(1, [(0, 10, 20), (1, 15, 25)]))


def test_stale_retries_follow_removals_even_after_reopening(tmp_path):
    packet = day(1, [(0, 600, 610), (1, 800, 805)])
    phone_use.save(tmp_path, packet)
    phone_use.save(tmp_path, {"kind":phone_use.FORGET,"packages":["org.example.video"]})
    phone_use.save(tmp_path, packet)
    assert "Video" not in str(report(tmp_path))
    assert "video" not in (tmp_path / phone_use.PRIVACY).read_text()
    phone_use.save(tmp_path, {"kind":phone_use.FORGET,"packages":None})
    phone_use.save(tmp_path, packet)
    assert report(tmp_path)["by_day"] == []
