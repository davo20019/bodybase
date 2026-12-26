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
        web.start(self.db_path, self.config)
        log.info("watching %s", ", ".join(self.sessions) or "nothing: no machines in config.toml")
        await asyncio.gather(self._ticks(), *(m.run() for m in self.monitors))

    async def _ticks(self):
        while True:
            for s in self.sessions.values():
                if self.is_paused():
                    s.close()
                else:
                    s.tick(time.time())
            await asyncio.sleep(1)
