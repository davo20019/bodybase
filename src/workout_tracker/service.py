"""Runs the monitors and saves workouts. No user interface, works on any platform."""
import asyncio
import logging
import time

from . import web
from .ble import Monitor
from .config import data_dir
from .sessions import Session
from .store import Store

log = logging.getLogger(__name__)
PAUSE_HOURS = 3  # tracking resumes by itself, so a forgotten pause loses little


class Service:
    def __init__(self, config, db_path=None):
        self.config = config
        self.db_path = db_path or data_dir() / "workouts.db"
        self.paused_until = 0
        self.sessions = {}
        self.auto_show = self.loop = None
        self.monitors = [Monitor(m, self._reading, self.is_paused) for m in config.machines]

    def is_paused(self):
        return time.time() < self.paused_until

    def pause(self):
        self.paused_until = time.time() + PAUSE_HOURS * 3600

    def resume(self):
        self.paused_until = 0

    def _reading(self, machine, t, reading):
        self.sessions[machine.name].reading(t, reading)

    async def run(self):
        store = Store(self.db_path)
        self.sessions = {m.name: Session(m, store, time.time(), self.config.weight_kg)
                         for m in self.config.machines}
        self.loop = asyncio.get_running_loop()
        server = web.start(self.db_path, self.config)
        if self.config.tv and server:
            self._start_tv(server)
        log.info("watching %s", ", ".join(self.sessions) or "nothing: no machines in config.toml")
        await asyncio.gather(self._ticks(), *(m.run() for m in self.monitors))

    def _start_tv(self, server):
        try:
            from .tv import AutoShow, Tv
        except ImportError as e:
            log.error("TV support is not installed: %s", e)
            return
        self.auto_show = AutoShow(Tv(self.config.tv, self.config.web_port, server.seen), self.tv_auto)

    @property
    def _tv_off(self):
        return data_dir() / "tv-auto-off"

    def tv_auto(self):
        return not self._tv_off.exists()

    def set_tv_auto(self, on):
        self._tv_off.unlink(missing_ok=True) if on else self._tv_off.touch()

    def show_on_tv(self):
        if self.auto_show:
            self.loop.call_soon_threadsafe(self.auto_show.show_now)

    async def _ticks(self):
        while True:
            for s in self.sessions.values():
                if self.is_paused():
                    s.close()
                else:
                    s.tick(time.time())
            if self.auto_show:
                self.auto_show.tick(time.time(), self.sessions.values())
            await asyncio.sleep(1)
