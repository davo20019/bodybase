"""The tracker must never be able to control a machine."""
import re
from pathlib import Path

import bodyreadout
from bodyreadout.ble import BASE, SUBSCRIBE

SOURCES = list(Path(bodyreadout.__file__).parent.glob("*.py"))


def test_no_code_writes_or_pairs():
    assert SOURCES
    for path in SOURCES:
        assert not re.search(r"write_gatt|\.pair\(|writeValue", path.read_text()), path.name


def test_only_data_characteristics_are_subscribed():
    used = {u[4:8] if u.startswith("0000") and u.endswith(BASE) else u for required, extras in SUBSCRIBE.values() for u in (required, *extras)}
    assert used == {"2ad1", "2ace", "2ad2", "2acd", "2a37", "fff1", "00000004-21a4-11e8-8812-000c2920efff"}
