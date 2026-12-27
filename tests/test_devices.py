"""Synthetic peripherals only. No host scans, pairing or personal records."""
import asyncio
import json
import struct
import threading
import urllib.error
import urllib.request
from types import SimpleNamespace

import pytest
from conftest import BIKE, T0, TREADMILL, replay

from bodyreadout import ble, config, ftms, live, report, web
from bodyreadout.devices import DeviceError
from bodyreadout.service import Service
from bodyreadout.sessions import Session
from bodyreadout.store import Store


def peripheral(name, address, *services):
    return (SimpleNamespace(name=name, address=address),
            SimpleNamespace(local_name=name, service_uuids=services, rssi=-45))


@pytest.fixture
def radio(monkeypatch):
    found = {
        "known": peripheral(BIKE.name, "a", ble.FTMS),
        "new": peripheral("Test machine", "b", ble.FTMS),
        "strap": peripheral("Test strap", "c", ble.HR_SERVICE),
        "other": peripheral("Other device", "d"),
        "same": peripheral("Test machine", "e", ble.FTMS),
    }

    async def discover(**kwargs):
        return found

    class Client:
        def __init__(self, dev):
            self.services = self
            self.address = dev.address

        def get_characteristic(self, uuid):
            if uuid in {"b": [ble.ROWER_DATA], "c": [ble.HEART_RATE],
                        "e": [ble.BIKE_DATA, ble.CROSS_TRAINER_DATA]}.get(self.address, []):
                return SimpleNamespace(properties=["notify"], service_uuid=ble.HR_SERVICE if uuid == ble.HEART_RATE else ble.FTMS)
            return None

        async def __aenter__(self):
            return self

        async def __aexit__(self, *_):
            pass

    async def idle(self):
        await asyncio.Event().wait()

    monkeypatch.setattr(ble.BleakScanner, "discover", discover)
    monkeypatch.setattr(ble, "BleakClient", Client)
    monkeypatch.setattr(ble.Monitor, "run", idle)
    return found


def test_live_changes_preserve_config_and_active_workout(tmp_path, radio):
    path = tmp_path / "config.toml"
    original = b'# original\n[[machines]]\nkind="bike"\nname="TEST-BIKE"\nresistance_scale=0.5\n'
    path.write_bytes(original)
    settings = config.load(path)
    svc = Service(settings, tmp_path / "test.db")
    api = svc.manager.request

    async def exercise():
        svc.store = Store(svc.db_path)
        svc.sync_devices()
        bike = svc.monitors[0]
        session = svc.sessions[BIKE.name]
        for t, r in replay(BIKE):
            svc._reading(BIKE, t, r)
        bike_id = svc.manager.state()["devices"][0]["id"]
        await api("rename", dict(id=bike_id, name="Home"))
        with pytest.raises(DeviceError, match="workout"):
            await api("forget", dict(id=bike_id))
        results = (await api("scan", {}))["nearby"]
        assert len(results) == 4 and results[0]["known"]
        add = dict(id=results[1]["id"], name="River", kind="rower")
        with pytest.raises(DeviceError):
            await api("connect", add)
        assert (await api("inspect", add))["kinds"] == ["rower"]
        with pytest.raises(DeviceError):
            await api("connect", add | {"kind": "bike"})
        state = await api("connect", add)
        with pytest.raises(DeviceError):
            await api("connect", add)
        assert bike is svc.monitors[0] and session is svc.sessions[BIKE.name] and session.active
        assert bike.machine.resistance_scale == 0.5
        assert svc.monitors[1].machine.address == "b"
        key = state["devices"][1]["id"]
        task = svc.tasks[key]
        await api("rename", dict(id=key, name="Rower"))
        assert svc.tasks[key] is task
        again = Service(settings, svc.db_path)
        assert [m.label for m in again.monitors] == ["Home", "Rower"]
        assert svc.monitors[1].machine == again.monitors[1].machine
        await api("forget", dict(id=key))
        await asyncio.sleep(0)
        assert task.cancelled() and list(svc.sessions) == [BIKE.name]
        session.close()
        await api("forget", dict(id=bike_id))
        assert not Service(settings, svc.db_path).monitors
        await api("enable", dict(id=bike_id))
        assert svc.monitors[0].machine == BIKE
        assert len(live.history(svc.store.db)) == 1
        svc.store.db.close()

    asyncio.run(exercise())
    assert path.read_bytes() == original


def test_profile_checks_and_existing_watch(tmp_path, radio):
    svc = Service(config.Config([TREADMILL], heart_rate="Existing"), tmp_path / "db")
    api = svc.manager.request

    async def check():
        results = (await api("scan", {"expanded": True}))["nearby"]
        with pytest.raises(DeviceError, match="No supported"):
            await api("inspect", results[3])
        assert (await api("inspect", results[4]))["kinds"] == ["bike", "elliptical"]
        strap = results[2] | {"kind": "heart_rate"}
        await api("inspect", strap)
        with pytest.raises(DeviceError, match="already"):
            await api("connect", strap)
        assert svc.watch.machine.name == "Existing"
        await api("forget", svc.manager.state()["devices"][1])
        await api("connect", strap)
        assert svc.watch.machine.address == "c" and svc._resting()
        assert not svc.manager.state()["devices"][1]["enabled"]
        await api("scan", {})
        with pytest.raises(DeviceError, match="expired"):
            await api("inspect", results[4])

    asyncio.run(check())


def test_manager_storage_failure_keeps_tracking(tmp_path, monkeypatch):
    path = tmp_path / "devices.json"
    path.write_text("{")
    svc = Service(config.Config([BIKE]), tmp_path / "db")
    assert svc.manager.error and svc.monitors[0].machine == BIKE
    with pytest.raises(DeviceError):
        asyncio.run(svc.manager.request("forget", svc.manager.state()["devices"][0]))
    assert path.read_text() == "{"
    path.unlink()
    svc = Service(config.Config([BIKE]), tmp_path / "db")

    def fail(*args):
        raise OSError

    monkeypatch.setattr("bodyreadout.devices.os.replace", fail)
    with pytest.raises(DeviceError):
        asyncio.run(svc.manager.request("forget", svc.manager.state()["devices"][0]))
    assert svc.monitors[0].machine == BIKE and not path.exists()


def test_address_survives_device_rename(monkeypatch):
    m = config.Machine("bike", "session-key", address="chosen")
    monitor = ble.Monitor(m, None, lambda: False)

    async def find(matches, **kwargs):
        assert matches(*peripheral("New name", "chosen"))
        assert not matches(*peripheral("session-key", "other"))

    monkeypatch.setattr(ble.BleakScanner, "find_device_by_filter", find)
    asyncio.run(monitor._session())


def test_devices_web_is_local_and_header_protected(tmp_path):
    server = web.make_server(tmp_path / "db", config.Config(), 0, lambda a, b: {"action": a})
    threading.Thread(target=server.serve_forever, daemon=True).start()
    url = f"http://127.0.0.1:{server.server_port}/devices"
    try:
        assert b"Connect device" in urllib.request.urlopen(url).read()
        ours = {"X-Workout": "1"}

        def request(headers):
            return urllib.request.urlopen(urllib.request.Request(url + "/state", b"{}", headers))

        assert json.load(request(ours)) == {"action": "state"}
        for headers in ({}, ours | {"Host": "tracker.local"}, ours | {"Host": "127.0.0.1:1"},
                        ours | {"Origin": "https://example.org"}):
            with pytest.raises(urllib.error.HTTPError) as exc:
                request(headers)
            assert exc.value.code == 403
    finally:
        server.shutdown()
        server.server_close()


def test_split_ftms_and_malformed_notifications():
    parser = ble.Parser(BIKE)
    assert parser.feed(ble.BIKE_DATA, struct.pack("<Hh", 0x41, 85)) is None
    assert parser.feed(ble.BIKE_DATA, struct.pack("<HH", 0, 900))["power_w"] == 85
    assert parser.feed(ble.BIKE_DATA, struct.pack("<HH", 0, 900))["power_w"] is None
    for decode in (ftms.decode_rower, ftms.decode_elliptical):
        with pytest.raises(ValueError):
            decode(bytes(4))


@pytest.mark.parametrize("kind", ["rower", "elliptical"])
def test_new_workout_end_to_end(tmp_path, store, kind, monkeypatch):
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path))
    m = config.Machine(kind, "Synthetic")
    session = Session(m, store, T0, weight_kg=75)
    parser = ble.Parser(m)
    for i in range(30):
        if kind == "rower":
            packet = struct.pack("<HBHHhB", 0x228, 48, i, 125, 100, 90)
            reading = parser.feed(ble.ROWER_DATA, packet)
            assert reading["speed_kmh"] == 14.4
        else:
            flags = 0x8948
            packet = flags.to_bytes(3, "little") + struct.pack("<HHHhhhB", 720, 24, 0xffff, 15, 0, 100, 90)
            reading = parser.feed(ble.CROSS_TRAINER_DATA, packet)
            assert reading["incline_pct"] == 1.5 and reading["speed_kmh"] == 7.2
        assert reading["heart_rate"] == 90 and reading["power_w"] == 100
        session.reading(T0+i, reading)
    now = live.state(store.db, T0+30)["live"]
    assert now["kind"] == kind and now["now"]["rate_per_min"] == 24 and now["route"] is None
    assert now["kcal_estimate"] is None
    session.tick(T0+100)
    [w] = live.history(store.db)
    assert w["avg_rate_per_min"] == 24 and w["avg_cadence_rpm"] is None
    assert w["distance_m"] == (120 if kind == "rower" else 60)
    assert "24 " in report.line(w)
    assert live.detail(store.db, w["id"])["ridge"]


def test_minimal_rower_no_invented_speed_or_distance(store):
    m = config.Machine("rower", "Example")
    session = Session(m, store, T0)
    parser = ble.Parser(m)
    for i in range(30):
        session.reading(T0+i, parser.feed(ble.ROWER_DATA, struct.pack("<HBH", 0, 40, i)))
    session.close()
    [w] = live.history(store.db)
    assert w["distance_m"] is None and w["avg_speed_kmh"] is None
    assert " mi" not in report.line(w)


@pytest.mark.parametrize("width", [1, 2])
def test_field_widths_keep_later_values_aligned(width):
    resistance = (7).to_bytes(width, "little")
    tail = struct.pack("<hB", 110, 90)
    bike = ftms.decode_bike(struct.pack("<HH", 0x260, 1800) + resistance + tail)
    cross = ftms.decode_elliptical(struct.pack("<HBH", 0x980, 0, 800) + resistance + tail)
    rower = ftms.decode_rower(struct.pack("<HBHh", 0x2a0, 52, 4, 110) + resistance + tail[2:])
    for record in (bike, cross, rower):
        assert record["heart_rate"] == 90 and record["resistance_raw"] == 7 and record["power_w"] == 110
    walk = ftms.decode_treadmill(struct.pack("<HH", 0x160, 500) + bytes(2 * width) + tail[2:])
    assert walk["heart_rate"] == 90 and walk["speed_kmh"] == 5


def test_upgrade_preserves_existing_samples_and_history(tmp_path, monkeypatch):
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path))
    path = tmp_path / "workouts.db"
    old = Store(path)
    s = Session(BIKE, old, T0)
    for t, r in replay(BIKE):
        s.reading(t, r)
    s.close()
    old.db.execute("ALTER TABLE samples DROP COLUMN rate_per_min")
    old.db.execute("ALTER TABLE workouts DROP COLUMN avg_rate_per_min")
    expected = live.history(old.db)
    assert expected[0]["kind"] == "bike"
    old.db.close()
    upgraded = Store(path)
    assert live.history(upgraded.db) == [expected[0] | {"avg_rate_per_min": None}]
    assert len(upgraded.samples(1)) == 180
    assert upgraded.samples(1)[-1]["resistance"] == 15
    upgraded.db.close()
