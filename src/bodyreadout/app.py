"""macOS menu bar app."""
import asyncio
import ctypes
import fcntl
import logging
import os
import subprocess
import sys
import threading
import time
from logging.handlers import RotatingFileHandler
from pathlib import Path

from bodyreadout import updates
import rumps
from CoreBluetooth import CBManager

from . import config, live, report
from .service import Service

log = logging.getLogger(__name__)


def setup_logging():
    handler = RotatingFileHandler(config.data_dir() / "tracker.log", maxBytes=1_000_000, backupCount=3,
                                  encoding="utf-8")
    logging.basicConfig(level=logging.INFO, handlers=[handler],
                        format="%(asctime)s %(levelname)s %(message)s")


def window_items():
    if not getattr(sys, "frozen", False):
        return []
    ui = ctypes.CDLL(str(Path(os.environ["RESOURCEPATH"]).parent / "Frameworks/BodyReadoutUI.dylib"))
    for name in ("installWindows", "openDashboard", "openAssistants", "openTransfer"):
        fn = getattr(ui, name)
        fn.argtypes, fn.restype = [], None

    @rumps.events.before_start
    def install():
        ui.installWindows()
        if "--background" not in sys.argv:
            ui.openDashboard()

    return [
        rumps.MenuItem("Dashboard", callback=lambda _: ui.openDashboard()),
        rumps.MenuItem("AI Assistants…", callback=lambda _: ui.openAssistants()),
        rumps.MenuItem("Move history to phone…", callback=lambda _: ui.openTransfer()), None,
    ]


def _header(title):
    item = rumps.MenuItem(title, callback=None)
    item._menuitem.setEnabled_(False)
    return item


def _native_ui():
    if not getattr(sys, "frozen", False):
        return None
    try:
        lib = ctypes.CDLL(str(Path(os.environ["RESOURCEPATH"]).parent / "Frameworks/BodyReadoutUI.dylib"))
        fn = lib.openDashboardURL
    except (OSError, AttributeError):
        return None
    fn.argtypes, fn.restype = [ctypes.c_char_p], None
    return fn


def phone_companion():
    # A confirmed phone migration or a transfer in progress owns the recorder.
    # In particular, never open the workout database for writing in this mode.
    menu = [_header("Phone mode"), rumps.MenuItem("Phone records workouts; Mac is companion", callback=None),
            None, *_window_group(), None,
            rumps.MenuItem("Open log", callback=lambda _: subprocess.run(
                ["/usr/bin/open", str(config.data_dir() / "tracker.log")], check=False)),
            None, rumps.MenuItem("Quit", callback=lambda _: rumps.quit_application())]
    rumps.App("BodyReadout", title="BodyReadout · Phone", menu=menu, quit_button=None).run()


def _window_group():
    return window_items()


class App(rumps.App):
    def __init__(self, service):
        super().__init__("BodyReadout", title="BodyReadout", quit_button=None)
        self.service = service
        self.bluetooth = rumps.MenuItem("Bluetooth blocked · Open Settings", callback=self.open_privacy)
        self.rows = [rumps.MenuItem(f"machine-{i}") for i, _ in enumerate(service.monitors)]
        self.watch = rumps.MenuItem("watch")
        self.last = rumps.MenuItem("last", callback=self.open_last)
        self.backup = rumps.MenuItem("Backup failed · Open log", callback=self.open_log)
        self.save_error = rumps.MenuItem("Readings not saving · Open log", callback=self.open_log)
        self.toggle = rumps.MenuItem("Pause 3h", callback=self.on_toggle)
        self.tv_now = rumps.MenuItem("Show on TV now", callback=lambda _: service.show_on_tv())
        self.tv_auto = rumps.MenuItem("Auto-show on TV", callback=self.on_tv_auto)
        tv = [self.tv_now, self.tv_auto] if service.config.tv else []
        wi = window_items()
        dash = wi[:1] if wi else []
        extra = wi[1:3] if wi else []
        quit_item = rumps.MenuItem("Quit", callback=self.on_quit)
        self.menu = [
            _header("Now"), self.toggle, self.watch, *tv, None,
            _header("Devices"), self.bluetooth, self.save_error, *self.rows,
            rumps.MenuItem("Add workout device…", callback=lambda _: self.open_page("devices#add")),
            rumps.MenuItem("Workout devices…", callback=lambda _: self.open_page("devices")), None,
            _header("Open"), *dash, self.last,
            rumps.MenuItem("History", callback=lambda _: self.open_page("history")),
            rumps.MenuItem("Strength", callback=lambda _: self.open_page("strength")),
            rumps.MenuItem("Routes", callback=lambda _: self.open_page("routes")), None,
            _header("System"), *extra, self.backup,
            rumps.MenuItem("Open log", callback=self.open_log),
            rumps.MenuItem("Open data folder", callback=self.open_data), None, quit_item]
        self.update = rumps.MenuItem("BodyReadout releases", callback=lambda _: subprocess.Popen(["/usr/bin/open", updates.RELEASES]))
        self.menu.insert_before("Quit", self.update)
        self.update._menuitem.setHidden_(True)
        self.available = None
        updates.automatic(lambda message: setattr(self, "available", message))
        self.refresh(None)
        rumps.Timer(self.refresh, 1).start()

    def refresh(self, _):
        if self.available:
            self.update.title = self.available.split(". https")[0]
            self.update._menuitem.setHidden_(False)
        denied = CBManager.authorization() in (1, 2)
        self.bluetooth._menuitem.setHidden_(not denied)
        current = None
        monitors, watch = self.service.monitors, self.service.watch
        while len(self.rows) < len(monitors):
            row = rumps.MenuItem(f"machine-{len(self.rows)}")
            self.menu.insert_before("watch", row)
            self.rows.append(row)
        for row in self.rows[len(monitors):]:
            row._menuitem.setHidden_(True)
        for row, m in zip(self.rows, monitors):
            row._menuitem.setHidden_(False)
            s = self.service.sessions.get(m.machine.name)
            started = s.started if s else None
            st = m.status
            if m.failing or st.startswith("connected, but NOT SAVING"):
                label = "Fix · not saving"
            elif st.startswith("error"):
                label = "Fix · connection error"
            elif st == "connected":
                label = "On"
            elif st == "paused":
                label = "Off · paused"
            elif st in ("starting", "searching"):
                label = "Starting…"
            else:
                label = "Off · not found" if st == "not found" else "Waiting"
            row.title = f"{report.ICON[m.machine.kind]} {m.label}: {label}"
            if started:
                current = f"{report.ICON[m.machine.kind]} {report.clock(time.time() - started)}"
        self.watch._menuitem.setHidden_(not watch)
        if watch:
            status = "connected over Wi-Fi" if self.service.on_wifi() else watch.status
            t, bpm = self.service.pulse
            if bpm and time.time() - t < 15:
                label = f"{bpm} bpm"
            elif status in ("connected", "connected over Wi-Fi"):
                label = "On"
            elif "error" in status:
                label = "Fix"
            else:
                label = "Waiting"
            self.watch.title = f"Heart rate · {label}"
        paused = self.service.is_paused()
        failing = any(m.failing or m.status.startswith("error") for m in self.service.monitors)
        self.save_error._menuitem.setHidden_(not failing)
        warning = denied or failing or self.service.backup_failed
        self.title = "BodyReadout · !" if warning else "BodyReadout · ⏸" if paused else current or "BodyReadout"
        self.backup._menuitem.setHidden_(not self.service.backup_failed)
        self.tv_auto.state = self.service.tv_auto()
        self.toggle.title = "Resume tracking" if paused else "Pause 3h"
        recent = self.last_workout()
        self.last.title = f"Last: {report.line(recent[0])}" if recent else "Last workout: none yet"
        self._last_id = recent[0].get("id") if recent else None

    def open_last(self, _):
        self.open_page(f"history#{self._last_id}" if getattr(self, "_last_id", None) else "history")

    def last_workout(self):
        if not self.service.sessions:  # the database may not exist yet
            return []
        db = live.connect(self.service.db_path)
        try:
            return live.recent(db, 1)
        finally:
            db.close()

    def on_toggle(self, _):
        self.service.resume() if self.service.is_paused() else self.service.pause()

    def on_tv_auto(self, _):
        self.service.set_tv_auto(not self.service.tv_auto())

    def open_page(self, name):
        url = f"http://localhost:{self.service.config.web_port}/{name}"
        native = _native_ui()
        if native is not None:
            native(url.encode("utf-8"))
        else:
            subprocess.run(["/usr/bin/open", url], check=False)

    def open_log(self, _):
        subprocess.run(["/usr/bin/open", str(config.data_dir() / "tracker.log")], check=False)

    def open_data(self, _):
        subprocess.run(["/usr/bin/open", str(config.data_dir())], check=False)

    def open_privacy(self, _):
        subprocess.run(["/usr/bin/open", "x-apple.systempreferences:com.apple.preference.security?Privacy_Bluetooth"],
                       check=False)

    def on_quit(self, _):
        rumps.quit_application()


def main():
    if getattr(sys, "frozen", False):
        # The GUI and the recorder have separate lifetimes during a phone transfer.
        gui = open(config.data_dir() / "desktop.lock", "a")
        try:
            fcntl.flock(gui, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        link = config.data_dir() / "phone-link"
        if (link / "adopted").is_file() or (link / "one-time").is_file():
            return phone_companion()
    setup_logging()
    lock = open(config.data_dir() / "tracker.lock", "w")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        log.info("already running")
        sys.exit(0)
    try:
        settings = config.load()
    except (ValueError, KeyError) as e:
        log.error("config.toml: %r", e)
        rumps.alert("BodyReadout: problem in config.toml", f"{e}\n\nFix the file, then open the app again.")
        sys.exit(0)
    service = Service(settings)
    # Keeps the Mac awake only while this app runs. Changes no settings.
    subprocess.Popen(["/usr/bin/caffeinate", "-i", "-w", str(os.getpid())])

    def background():
        try:
            asyncio.run(service.run())
        except BaseException:
            log.exception("tracker stopped")
            logging.shutdown()
            os._exit(1)  # launchd restarts it

    app = App(service)
    threading.Thread(target=background, daemon=True).start()
    app.run()
