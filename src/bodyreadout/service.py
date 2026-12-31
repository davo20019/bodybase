"""Runs the monitors and saves workouts. No user interface, works on any platform."""
import asyncio
import logging
import time
from types import SimpleNamespace

from . import backup, strength, watch, web
from .ble import Monitor
from .config import data_dir
from .devices import DeviceError, HEART, Manager
from .sessions import Session
from .store import Store
from .followup import Followup

log = logging.getLogger(__name__)
BACKUP_EVERY = 600  # seconds between checks for something new to copy
WATCH_FRESH = 5  # seconds a heart rate from the watch counts as current
PAUSE_HOURS = 3  # tracking resumes by itself, so a forgotten pause loses little


class Service:
    def __init__(self, config, db_path=None):
        self.config = config
        self.db_path = db_path or data_dir() / "workouts.db"
        self.backup_folder = config.backup_folder or self.db_path.parent / "backups"
        self.backup_failed = False
        self.paused_until = 0
        self.sessions = {}
        self.followup = Followup()
        self.auto_show = self.loop = None
        self.pulse = (0, None)
        self.pulse_file, self.wifi_at = watch.LIVE, 0
        self.tracking, self.tasks = {}, {}
        self.monitors, self.watch = [], None
        self.store = None
        self.manager = Manager(self)
        self.sync_devices()

    def check_removal(self, updated):
        for key, monitor in self.tracking.items():
            if key in updated and updated[key].enabled:
                continue
            if monitor is self.watch:
                busy = not self._resting()
            else:
                session = self.sessions.get(monitor.machine.name)
                busy = session and session.active
            if busy:
                raise DeviceError("Wait until the workout and heart rate follow-up have finished.")

    def sync_devices(self):
        """Keep unchanged monitors and their sessions running, including during a rename."""
        enabled = {key: d for key, d in self.manager.devices.items() if d.enabled}
        # A confirmed migration retires this profile's equipment monitors. The dedicated
        # recorder uses a separate database and an explicit subset of the device registry.
        if self.db_path.name == "workouts.db" and (self.db_path.parent / "phone-link" / "adopted").is_file():
            enabled = {}
            self.manager.error = "History moved to the phone. Use the computer link for assigned machines."
        for key in self.tracking.keys() - enabled.keys():
            m = self.tracking.pop(key)
            m.retired = True
            if task := self.tasks.pop(key, None):
                task.cancel()
            if m is self.watch:
                self.pulse = (0, None)
            else:
                self.sessions.pop(m.machine.name, None)
        for key, d in enabled.items():
            machine = d.machine
            if key not in self.tracking:
                self.tracking[key] = (Monitor(machine, self._heart_rate, self._resting) if machine.kind == HEART
                                      else Monitor(machine, self._reading, self.is_paused))
            monitor = self.tracking[key]
            monitor.label = d.label
            if self.store and key not in self.tasks:
                if machine.kind != HEART:
                    self.sessions[machine.name] = Session(machine, self.store, time.time(), self.config.weight_kg)
                self.tasks[key] = asyncio.create_task(monitor.run())
        self.monitors = [m for m in self.tracking.values() if m.machine.kind != HEART]
        self.watch = next((m for m in self.tracking.values() if m.machine.kind == HEART), None)

    def device_request(self, action, body):
        """HTTP handlers run on worker threads. BLE and the writable DB stay on our loop."""
        future = asyncio.run_coroutine_threadsafe(self.manager.request(action, body), self.loop)
        try:
            return future.result(timeout=30)
        except TimeoutError:
            future.cancel()
            raise DeviceError("Device operation timed out. Refresh and try again.") from None

    def is_paused(self):
        return time.time() < self.paused_until

    def pause(self):
        self.followup.reset()
        self.pulse = (0, None)
        self.paused_until = time.time() + PAUSE_HOURS * 3600

    def resume(self):
        self.paused_until = 0

    def _resting(self):
        return self.is_paused() or not (any(s.active for s in self.sessions.values()) or self.followup.pending(time.time()))

    def _heart_rate(self, _, t, reading):
        if self.is_paused():
            return
        self.pulse = t, reading["heart_rate"]
        self.followup.sample(t, self.pulse[1])

    def _wifi_heart_rate(self, now):
        """The watch can also send its pulse over Wi-Fi, by itself. Used only during a workout and just after."""
        if self._resting():
            return
        got = watch.live_pulse(self.pulse_file)
        if got and got[0] > self.wifi_at and -2 <= now - got[0] <= WATCH_FRESH:
            self.wifi_at = got[0]
            if got[0] > self.pulse[0]:
                self._heart_rate(None, got[0], {"heart_rate": got[1]})

    def on_wifi(self):
        return time.time() - self.wifi_at <= WATCH_FRESH

    def _reading(self, machine, t, reading):
        at, bpm = self.pulse
        if bpm and t - at <= WATCH_FRESH:  # steadier than the machine's hand sensors
            reading = reading | {"heart_rate": bpm}
        session = self.sessions[machine.name]
        session.reading(t, reading)
        if session.active and session.last_moving == t:
            self.followup.moving(session)

    async def run(self):
        self.store = Store(self.db_path)
        self.loop = asyncio.get_running_loop()
        self.sync_devices()
        server = web.start(self.db_path, self.config, self.device_request)
        try:
            if self.config.tv and server:
                self._start_tv(server)
            log.info("Watching %d fitness machines", len(self.sessions))
            await asyncio.gather(self._ticks(), self._backups())
        finally:
            for task in self.tasks.values():
                task.cancel()
            await asyncio.gather(*self.tasks.values(), return_exceptions=True)
            if server:
                await asyncio.to_thread(server.shutdown)
                server.server_close()
            self.store.db.close()

    def _start_tv(self, server):
        try:
            from .tv import AutoShow, Tv
        except ImportError as e:
            log.error("TV support is not installed: %s", e)
            return
        self.auto_show = AutoShow(Tv(self.config.tv, self.config.web_port, server.seen, self.db_path.parent / "tv-page-open"), self.tv_auto)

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

    def back_up_if_due(self):
        try:
            if backup.is_due(self.db_path, self.backup_folder):
                backup.make(self.db_path, self.backup_folder)
            self.backup_failed = False
        except Exception:
            if not self.backup_failed:  # say it once, not every ten minutes
                log.exception("backup failed: %s", self.backup_folder)
            self.backup_failed = True

    async def _backups(self):
        while True:
            await asyncio.sleep(30)
            await asyncio.to_thread(self.back_up_if_due)
            await asyncio.sleep(BACKUP_EVERY - 30)

    async def _ticks(self):
        while True:
            if (self.monitors and not any(s.active for s in self.sessions.values())
                    and (self.db_path.parent / "phone-link" / "adopted").is_file()):
                self.sync_devices()
            for s in self.sessions.values():
                if self.is_paused():
                    s.close()
                else:
                    s.tick(time.time())
            now = time.time()
            self._wifi_heart_rate(now)
            lifting = strength.active_id(self.db_path, now)
            if lifting:
                self.followup.reset()
            else:
                try:
                    self.followup.flush(now)
                except Exception:
                    log.exception("Could not save recovery summary")
                    self.followup.reset()
            if self.auto_show:
                extra = [SimpleNamespace(id=f"s{lifting}", active=True, started=0, last_moving=now)] if lifting else []
                self.auto_show.tick(now, [*self.sessions.values(), *extra])
            await asyncio.sleep(1)
