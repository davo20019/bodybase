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
