import asyncio
import re
from pathlib import Path
from types import SimpleNamespace

import pytest

tv = pytest.importorskip("workout_tracker.tv")


@pytest.mark.parametrize("on, app, free", [
    (False, None, True),
    (False, "com.google.android.youtube.tv", True),        # off, remembers the last app
    (True, "com.google.android.tvlauncher", True),
    (True, "com.google.android.backdrop", True),           # screensaver
    (True, "com.google.android.youtube.tv", False),
    (True, "com.mediatek.wwtv.tvcenter", False),           # a console on HDMI
    (True, None, False),
    (None, None, False),                                   # no answer
])
def test_only_a_free_tv_is_used(on, app, free):
    assert tv.is_free(on, app) is free


def test_never_sends_key_presses():
    assert not re.search(r"send_key|send_text|send_launch", Path(tv.__file__).read_text())


class FakeTv:
    def __init__(self, free_after=0):
        self.opened, self.log, self.free_after = False, [], free_after

    async def show(self, force=False, settle=0):
        self.free_after -= 1
        self.opened = self.free_after < 0
        self.log.append("show" if self.opened else "busy")
        return self.opened

    async def close(self):
        self.opened = False
        self.log.append("close")


def run(steps, enabled=True, free_after=0):
    async def go():
        fake = FakeTv(free_after)
        auto = tv.AutoShow(fake, lambda: enabled)
        for now, session in steps:
            auto.tick(now, [session] if session else [])
            await asyncio.sleep(0)
            await asyncio.sleep(0)
        return fake.log
    return asyncio.run(go())


def workout(id, started, last_moving):
    return SimpleNamespace(id=id, active=True, started=started, last_moving=last_moving)


def test_opens_once_per_workout_then_closes():
    steps = [(t, workout(1, 0, t)) for t in range(60)] + [(t, None) for t in range(60, 400)]
    assert run(steps) == ["show", "close"]


def test_a_bump_does_not_open_it():
    assert run([(t, workout(1, 0, min(t, 2))) for t in range(60)]) == []


def test_can_be_turned_off():
    assert run([(t, workout(1, 0, t)) for t in range(60)], enabled=False) == []


def test_keeps_looking_while_in_use_then_opens_once():
    assert run([(t, workout(1, 0, t)) for t in range(120)], free_after=2) == ["busy", "busy", "show"]


def test_a_restart_still_closes_the_page(tmp_path):
    flag = tmp_path / "open"
    tv.Tv("TV", 0, {}, flag).opened = True
    after = tv.Tv("TV", 0, {}, flag)
    assert after.opened
    closed = []

    async def close():
        after.opened = False
        closed.append(now)

    async def go():
        nonlocal now
        after.close = close
        auto = tv.AutoShow(after, lambda: True)
        for now in range(1000, 1400):
            auto.tick(now, [])
            await asyncio.sleep(0)
            await asyncio.sleep(0)

    now = 0
    asyncio.run(go())
    assert closed == [1000 + tv.CLOSE_AFTER + 1] and not flag.exists()


class FakeCast:
    def __init__(self, host):
        self.cast_info, self.launched = SimpleNamespace(host=host), {}
        self.app_id, self.status = None, SimpleNamespace(namespaces=[tv.APP_NAMESPACE])

    def wait(self, timeout):
        pass

    def register_handler(self, handler):
        handler.load_url = lambda *a, **k: None

    def start_app(self, app, timeout=10):
        self.app_id, self.launched[app] = app, timeout


@pytest.fixture
def network(monkeypatch):
    """What the network says: names by address, and which TVs are announced."""
    net = SimpleNamespace(names={}, announced=[], searches=0)

    def search(friendly_names, discovery_timeout):
        net.searches += 1
        return [FakeCast(h) for h in net.announced if net.names[h] in friendly_names], SimpleNamespace(stop_discovery=lambda: None)

    def info(host, timeout):
        return SimpleNamespace(friendly_name=net.names[host], uuid=None, model_name="") if host in net.names else None
    monkeypatch.setattr(tv.pychromecast, "get_listed_chromecasts", search)
    monkeypatch.setattr(tv.pychromecast, "get_chromecast_from_host", lambda host, timeout: FakeCast(host[0]))
    monkeypatch.setattr(tv.dial, "get_device_info", info)
    return net


def test_finds_a_tv_that_stopped_announcing_itself(tmp_path, network):
    t = tv.Tv("Den", 0, {}, tmp_path / "open")
    assert t._find() == (None, None)
    network.names, network.announced = {"192.0.2.5": "Den"}, ["192.0.2.5"]
    assert t._find()[0].cast_info.host == "192.0.2.5"
    network.announced = []
    after_restart = tv.Tv("Den", 0, {}, tmp_path / "open")
    assert after_restart._find()[0].cast_info.host == "192.0.2.5"


def test_another_tv_at_the_old_address_is_left_alone(tmp_path, network):
    (tmp_path / "tv-address").write_text("192.0.2.5")
    t = tv.Tv("Den", 0, {}, tmp_path / "open")
    network.names = {"192.0.2.5": "Bedroom"}
    assert t._find() == (None, None)
    network.names["192.0.2.9"], network.announced = "Den", ["192.0.2.9"]
    assert t._find()[0].cast_info.host == "192.0.2.9"
    assert (tmp_path / "tv-address").read_text() == "192.0.2.9"


def test_waits_for_a_slow_tv(monkeypatch):
    monkeypatch.setattr(tv.time, "sleep", lambda s: None)
    t, cast = tv.Tv("Den", 0, {"127.0.0.1": tv.time.time() + 60}), FakeCast("127.0.0.1")
    t._open(cast, "127.0.0.1")
    assert cast.launched == {tv.VIEWER: tv.LAUNCH_WAIT} and tv.LAUNCH_WAIT >= 30


def test_a_page_hidden_behind_the_home_screen_is_opened_again(tmp_path, network):
    network.names, network.announced = {"192.0.2.5": "Den"}, ["192.0.2.5"]
    t = tv.Tv("Den", 0, {}, tmp_path / "open")
    front, opens = ["com.google.android.tvlauncher"], []
    t._leave = lambda *a: None

    async def status(host):
        return True, front[0]

    def load(cast, host):
        opens.append(host)
        t.seen[host] = tv.time.time()
        if len(opens) == 2:
            front[0] = tv.CAST
    t.status, t._open = status, load
    assert asyncio.run(t.show()) is False and t.opened  # still closed after the workout
    assert asyncio.run(t.show()) is True
    assert asyncio.run(t.show()) is True and len(opens) == 2
    front[0] = "com.google.android.youtube.tv"
    assert asyncio.run(t.show()) is False and len(opens) == 2  # someone is watching something else
