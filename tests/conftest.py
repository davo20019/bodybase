import json
from pathlib import Path

import pytest

from workout_tracker.ble import BASE, Parser
from workout_tracker.config import Machine
from workout_tracker.store import Store

T0 = 1_700_000_000
BIKE = Machine("bike", "TEST-BIKE", 0.5)
TREADMILL = Machine("treadmill", "TEST-TREADMILL")


def replay(machine):
    """Readings from a recorded workout, exactly as the live monitor would produce them."""
    parser, out = Parser(machine), []
    for line in (Path(__file__).parent / f"fixtures/{machine.kind}.jsonl").open():
        r = json.loads(line)
        uuid = r["uuid"] if "-" in r["uuid"] else f"0000{r['uuid']}{BASE}"
        reading = parser.feed(uuid, bytes.fromhex(r["hex"]))
        if reading:
            out.append((T0 + r["t"], reading))
    return out


@pytest.fixture
def store(tmp_path):
    return Store(tmp_path / "test.db")
