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
