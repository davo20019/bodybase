"""Opens the workout page on a Google TV, without interrupting anyone.

Two connections are needed. Google Cast opens the page, but can't tell whether
someone is using another input, such as a game console. The Android TV remote
protocol can, after pairing once, so it is used to read status and nothing
else: this module never sends a key press.
"""
import asyncio
import logging
import os
import socket
import time

import pychromecast
from androidtvremote2 import AndroidTVRemote
from pychromecast import dial
from pychromecast.controllers.dashcast import APP_NAMESPACE, DashCastController

from . import config

log = logging.getLogger(__name__)
VIEWER = "84912283"  # DashCast, a free Cast app that shows a web page
HOME_SCREENS = {"com.google.android.tvlauncher", "com.google.android.apps.tv.launcherx",
                "com.google.android.leanbacklauncher",
                "com.google.android.backdrop"}  # the last one is the screensaver
CAST = "com.google.android.apps.mediashell"  # what the TV calls the app in front while it shows a Cast page
RETRY_AFTER = 20     # seconds between looks at a TV that was in use
LAUNCH_WAIT = 45     # seconds; a TV that was asleep can need more than the library's 10
CLOSE_AFTER = 180    # seconds the summary stays up after a workout


def is_free(is_on, app):
    """Only a definite yes counts. Unknown means someone may be watching."""
    return is_on is False or (is_on is True and app in HOME_SCREENS)


def remote(host):
    os.umask(0o077)  # the key lets its holder control the TV
    d = config.data_dir()
    return AndroidTVRemote("Workout Tracker", str(d / "tv-cert.pem"), str(d / "tv-key.pem"), host)


def _wait(condition, seconds):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if condition():
            return True
        time.sleep(0.3)
    return False


class Tv:
    def __init__(self, name, port, seen, flag=None):
        self.flag = flag  # a file that remembers, across restarts, that we opened the page
        self.address = flag and flag.with_name("tv-address")  # where the TV was last found
        self.name, self.port, self.seen = name, port, seen  # seen: address -> last page request
        self._opened, self.busy_with = bool(flag and flag.exists()), ""

    @property
    def opened(self):
        return self._opened

    @opened.setter
    def opened(self, value):
        self._opened = value
        if self.flag and value:
            self.flag.touch()
        elif self.flag:
            self.flag.unlink(missing_ok=True)

    def _remembered(self):
        """The TV at its last address, if it is still the one there. Some TVs at times announce only an IPv6
        address, which the Cast library ignores, though they still answer at their usual one."""
        try:
            host = self.address.read_text().strip() if self.address else ""
        except OSError:
            return None
        found = dial.get_device_info(host, timeout=5) if host else None
        if not found or found.friendly_name != self.name:
            return None
        return pychromecast.get_chromecast_from_host((host, 8009, found.uuid, found.model_name, found.friendly_name), timeout=10)

    def _find(self):
        cast, browser = self._remembered(), None
        if cast is None:
            casts, browser = pychromecast.get_listed_chromecasts(friendly_names=[self.name], discovery_timeout=10)
            if not casts:
                browser.stop_discovery()
                return None, None
            cast = casts[0]
        try:
            cast.wait(timeout=10)
        except Exception:
            self._leave(cast, browser)
            raise
        if self.address:
            self.address.write_text(cast.cast_info.host)
        return cast, browser

    def showing(self, host):
        return time.time() - self.seen.get(host, 0) < 10

    async def in_front(self, host):
        """A TV that just woke can load the page and still show its home screen. If it won't say, assume it's fine."""
        on, app = await self.status(host)
        return on is None or bool(on) and app in (CAST, None)

    async def status(self, host):
        r = remote(host)
        try:
            await asyncio.wait_for(r.async_connect(), 8)
            for _ in range(15):
                if r.is_on is False or (r.is_on and r.current_app):
                    break
                await asyncio.sleep(0.2)
            return r.is_on, r.current_app
        except Exception as e:
            log.warning("TV: can't read status (%s)", e or type(e).__name__)
            return None, None
        finally:
            r.disconnect()

    async def show(self, force=False, settle=0):
        """Open the page. Unless forced, only when nobody is using the TV.

        settle: look again after this long, in case someone is only passing through the home screen.
        """
        cast, browser = await asyncio.to_thread(self._find)
        if cast is None:
            log.warning("TV: %r not found on the network", self.name)
            return False
        try:
            host = cast.cast_info.host
            if self.showing(host) and await self.in_front(host):
                return True
            if not force:
                for wait in (0, settle) if settle else (0,):
                    await asyncio.sleep(wait)
                    on, app = await self.status(host)
                    if not is_free(on, app):
                        if app != self.busy_with:
                            log.info("TV: in use or unknown (%s), leaving it alone", app)
                        self.busy_with = app
                        return False
            await asyncio.to_thread(self._open, cast, host)
            self.opened = self.showing(host)
            self.busy_with = ""
            if self.opened and not await self.in_front(host):  # tried again later, unless the TV is in use by then
                log.info("TV: page loaded behind the home screen")
                return False
            log.info("TV: page %s", "open" if self.opened else "did not load")
            return self.opened
        finally:
            await asyncio.to_thread(self._leave, cast, browser)

    def _open(self, cast, host):
        if cast.app_id == VIEWER:  # it ignores a new page while one is open
            cast.quit_app()
            _wait(lambda: cast.app_id != VIEWER, 10)
            time.sleep(2)
        viewer = DashCastController()
        cast.register_handler(viewer)
        cast.start_app(VIEWER, timeout=LAUNCH_WAIT)
        if not _wait(lambda: cast.app_id == VIEWER and APP_NAMESPACE in (cast.status.namespaces or []), 25):
            return
        time.sleep(2)  # it says it's ready slightly before it is
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect((host, 9))  # sends nothing, finds which of our addresses the TV can reach
            address = s.getsockname()[0]
        viewer.load_url(f"http://{address}:{self.port}/", force=True)
        _wait(lambda: self.showing(host), 15)

    async def close(self):
        """Close the page, but only if it is still what the TV is showing."""
        self.opened = False
        cast, browser = await asyncio.to_thread(self._find)
        if cast is None:
            return
        try:
            if cast.app_id == VIEWER and self.showing(cast.cast_info.host):
                await asyncio.to_thread(cast.quit_app)
                log.info("TV: page closed")
            else:
                log.info("TV: page was already gone (app %s)", cast.app_id)
        finally:
            await asyncio.to_thread(self._leave, cast, browser)

    @staticmethod
    def _leave(cast, browser):
        cast.disconnect(timeout=5)
        if browser:
            browser.stop_discovery()


class AutoShow:
    """Opens the page once per workout, as soon as the TV is free, and closes it a while after."""

    def __init__(self, tv, enabled):
        self.tv, self.enabled = tv, enabled
        self.handled, self.tried, self.next_try = None, None, 0
        self.last_active, self.task = None, None  # set on the first tick

    def tick(self, now, sessions):
        if self.task and not self.task.done():
            return
        if self.last_active is None:
            self.last_active = now
        active = [s for s in sessions if s.active]
        if active:
            self.last_active = now
            s = max(active, key=lambda s: s.last_moving)
            # Once per workout: if you switch the TV to something else, it stays there.
            # A pause isn't the moment for it to pop up.
            if s.id != self.handled and now - s.last_moving < 5 and s.last_moving - s.started >= 5 and self.enabled():
                if s.id != self.tried or now >= self.next_try:
                    self.task = asyncio.create_task(self._run(self._open(s.id, now)))
        elif self.tv.opened and now - self.last_active > CLOSE_AFTER:
            self.task = asyncio.create_task(self._run(self.tv.close()))

    async def _open(self, workout, now):
        again = workout == self.tried
        self.tried, self.next_try = workout, now + RETRY_AFTER
        if await self.tv.show(settle=10 if again else 0):
            self.handled = workout

    def show_now(self):
        self.last_active = None  # leave it up for the full time
        self.task = asyncio.create_task(self._run(self.tv.show(force=True)))

    @staticmethod
    async def _run(work):
        try:
            await work
        except Exception:
            log.exception("TV: failed")  # tracking must carry on regardless


async def pair(name, ask):
    casts, browser = await asyncio.to_thread(
        pychromecast.get_listed_chromecasts, friendly_names=[name], discovery_timeout=10)
    browser.stop_discovery()
    if not casts:
        raise SystemExit(f"No TV called {name!r} found on this network.")
    r = remote(casts[0].cast_info.host)
    await r.async_generate_cert_if_missing()
    await r.async_start_pairing()
    await r.async_finish_pairing(await asyncio.to_thread(ask))
