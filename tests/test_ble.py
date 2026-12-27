"""The connection loop, run against a fake machine."""
import asyncio

import pytest
from conftest import BIKE

from workout_tracker import ble

PACKET = bytes.fromhex("64000000000014000000")


class FakeServices:
    def get_characteristic(self, uuid):
        return uuid if uuid == ble.BIKE_DATA else None


class FakeClient:
    connections = 0

    def __init__(self, device):
        self.services, self.is_connected = FakeServices(), True

    async def __aenter__(self):
        FakeClient.connections += 1
        return self

    async def __aexit__(self, *_):
        self.is_connected = False

    async def start_notify(self, uuid, callback):
        callback(None, PACKET)
        callback(None, b"\x64")  # a corrupt packet must not break anything
        asyncio.get_running_loop().call_later(0.05, setattr, self, "is_connected", False)


@pytest.fixture
def fake(monkeypatch):
    FakeClient.connections = 0

    async def find(*_, **__):
        return object()

    real_sleep = asyncio.sleep
    monkeypatch.setattr(ble.asyncio, "sleep", lambda s: real_sleep(min(s, 0.02)))
    monkeypatch.setattr(ble, "BleakClient", FakeClient)
    monkeypatch.setattr(ble.BleakScanner, "find_device_by_filter", find)


async def run_for(monitor, seconds):
    with pytest.raises(asyncio.TimeoutError):
        await asyncio.wait_for(monitor.run(), seconds)


def test_reconnects_after_a_dropout(fake):
    got = []
    asyncio.run(run_for(ble.Monitor(BIKE, lambda m, t, r: got.append(r), lambda: False), 0.6))
    assert FakeClient.connections >= 2
    assert got[0]["resistance"] == 10


def test_paused_never_connects(fake):
    monitor = ble.Monitor(BIKE, lambda *_: None, lambda: True)
    asyncio.run(run_for(monitor, 0.2))
    assert FakeClient.connections == 0 and monitor.status == "paused"


def test_failure_to_save_is_shown_and_clears():
    broken = True

    def save(*_):
        if broken:
            raise RuntimeError("disk full")

    monitor = ble.Monitor(BIKE, save, lambda: False)
    monitor._deliver({})
    assert monitor.failing and "NOT SAVING" in monitor.status
    broken = False
    monitor._deliver({})
    assert not monitor.failing and monitor.status == "connected"


def test_heart_rate_packets():
    assert ble.heart_rate(b"\x00\x5c") == 92
    assert ble.heart_rate(b"\x01\x2c\x01") == 300
    assert ble.heart_rate(b"\x06\x5c") == 92      # touching skin
    assert ble.heart_rate(b"\x04\x5c") is None    # not touching
    with pytest.raises(ValueError):
        ble.heart_rate(b"\x01\x2c")


def test_watch_pulse_is_used_only_while_fresh(tmp_path):
    from conftest import T0, replay
    from workout_tracker.config import Config
    from workout_tracker.service import Service
    from workout_tracker.sessions import Session
    from workout_tracker.store import Store
    s = Service(Config([BIKE], heart_rate="Watch"), tmp_path / "w.db")
    store = Store(s.db_path)
    s.sessions = {BIKE.name: Session(BIKE, store, T0)}
    assert s._resting()
    r = next(r for _, r in replay(BIKE) if r["cadence_rpm"])
    s._heart_rate(None, T0, {"heart_rate": 111})
    s._reading(BIKE, T0 + 1, r)
    s._reading(BIKE, T0 + 9, r)
    assert not s._resting()
    assert [x["heart_rate"] for x in store.samples(1)] == [111, None]


def test_watch_pulse_over_wifi_needs_no_bluetooth(tmp_path):
    import json
    from conftest import T0, replay
    from workout_tracker.config import Config
    from workout_tracker.service import Service
    from workout_tracker.sessions import Session
    from workout_tracker.store import Store
    s = Service(Config([BIKE]), tmp_path / "w.db")
    s.pulse_file = tmp_path / "live-pulse.json"
    store = Store(s.db_path)
    s.sessions = {BIKE.name: Session(BIKE, store, T0)}
    r = next(r for _, r in replay(BIKE) if r["cadence_rpm"]) | {"heart_rate": 70}  # the hand sensors

    def second(t, at=None, bpm=None, kind="live-pulse-v1"):
        if at:
            s.pulse_file.write_text(json.dumps({"kind": kind, "at": int(at * 1000), "bpm": bpm}))
        s._wifi_heart_rate(t)
        s._reading(BIKE, t, r)

    second(T0, T0, 100)           # not working out yet, so not looked at
    second(T0 + 1, T0 + 1, 101)
    second(T0 + 7)                # the watch went quiet
    second(T0 + 8, T0 + 2, 102)   # too old
    second(T0 + 9, T0 + 9, 103, "something else")
    second(T0 + 10, T0 + 10, 0)
    s.pulse_file.write_text("{")
    second(T0 + 11)
    second(T0 + 12, T0 + 12, 104)
    assert [x["heart_rate"] for x in store.samples(1)] == [70, 101, 70, 70, 70, 70, 70, 104]


def test_newest_watch_pulse_wins_and_a_pause_ignores_it(tmp_path):
    import json
    from types import SimpleNamespace
    from conftest import T0
    from workout_tracker.config import Config
    from workout_tracker.service import Service
    s = Service(Config([BIKE]), tmp_path / "w.db")
    s.pulse_file = tmp_path / "live-pulse.json"
    s.sessions = {"x": SimpleNamespace(active=True)}
    s.pulse_file.write_text(json.dumps({"kind": "live-pulse-v1", "at": T0 * 1000, "bpm": 100}))
    s._heart_rate(None, T0 + 1, {"heart_rate": 111})  # Bluetooth, a second newer
    s._wifi_heart_rate(T0 + 1)
    assert s.pulse == (T0 + 1, 111)
    s.pause()
    s.pulse_file.write_text(json.dumps({"kind": "live-pulse-v1", "at": (T0 + 2) * 1000, "bpm": 100}))
    s._wifi_heart_rate(T0 + 2)
    assert s.pulse == (0, None)
