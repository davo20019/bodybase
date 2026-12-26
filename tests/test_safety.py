"""The tracker must never be able to control a machine."""
import re
from pathlib import Path

import workout_tracker
from workout_tracker.ble import SUBSCRIBE

SOURCES = list(Path(workout_tracker.__file__).parent.glob("*.py"))


def test_no_code_writes_or_pairs():
    assert SOURCES
    for path in SOURCES:
        assert not re.search(r"write_gatt|\.pair\(|writeValue", path.read_text()), path.name


def test_only_data_characteristics_are_subscribed():
    used = {u[4:8] for required, extras in SUBSCRIBE.values() for u in (required, *extras)}
    assert used == {"2ad2", "2acd", "fff1"}
