from datetime import datetime

import anyio
import pytest

from test_arrivals import home, put, weigh  # noqa: F401
from workout_tracker import latest


class Clock(datetime):
    @classmethod
    def now(cls, tz=None):
        return cls(2027, 1, 15, 22, 0)


@pytest.fixture(autouse=True)
def today(monkeypatch):
    monkeypatch.setattr(latest, "datetime", Clock)


def ms(*when):
    return int(datetime(*when).timestamp() * 1000)


def test_nothing_measured_is_empty(home):  # noqa: F811
    assert latest.blood_sugar() == latest.blood_pressure() == latest.body_weight() == ""


def test_the_newest_reading_in_one_sentence(home):  # noqa: F811
    for name, at, value in (("1.json", ms(2027, 1, 15, 21, 5), 123), ("2.json", ms(2027, 1, 15, 8, 0), 111)):
        put(home, "glucose", name, {"kind": "glucose-v1", "at": at, "mg_dl": value, "when": "bedtime"})
    assert latest.blood_sugar() == "Blood sugar 123 mg/dL at 9:05 PM"
    put(home, "pressure", "1.json", {"kind": "pressure-v1", "at": ms(2027, 1, 14, 7, 30), "systolic": 121, "diastolic": 77})
    assert latest.blood_pressure() == "Blood pressure 121/77 mmHg on Jan 14 at 7:30 AM"
    weigh(home, 70, ms(2026, 12, 31, 12, 0))
    assert latest.body_weight() == "Weight 154.3 lb on Dec 31, 2026 at 12:00 PM"


def test_stepping_on_again_changes_nothing_until_the_weight_does(home):  # noqa: F811
    weigh(home, 70, ms(2027, 1, 14, 13, 21))  # the same weight the day before is another weigh-in
    weigh(home, 70, ms(2027, 1, 15, 13, 21))
    first = latest.body_weight()
    assert first == "Weight 154.3 lb at 1:21 PM"
    for minute in (22, 31, 32):
        weigh(home, 70, ms(2027, 1, 15, 13, minute))
        assert latest.body_weight() == first
    weigh(home, 71, ms(2027, 1, 15, 13, 35))
    assert latest.body_weight() == "Weight 156.5 lb at 1:35 PM"


def test_assistants_can_read_them(home):  # noqa: F811
    ai = pytest.importorskip("workout_tracker.ai")
    put(home, "glucose", "1.json", {"kind": "glucose-v1", "at": ms(2027, 1, 15, 21, 5), "mg_dl": 123})

    async def read(kind):
        return [c.content for c in await ai.server.read_resource(f"bodybase://latest/{kind}")]
    assert anyio.run(read, "blood_sugar") == ["Blood sugar 123 mg/dL at 9:05 PM"]
    assert anyio.run(read, "blood_pressure") == anyio.run(read, "weight") == [""]
