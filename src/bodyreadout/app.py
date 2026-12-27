"""macOS menu bar app."""
import asyncio
import fcntl
import logging
import os
import subprocess
import sys
import threading
import time
from logging.handlers import RotatingFileHandler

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


class App(rumps.App):
    def __init__(self, service):
        super().__init__("BodyReadout", title="🏋️", quit_button=None)
        self.service = service
        self.bluetooth = rumps.MenuItem("Allow Bluetooth in System Settings…", callback=self.open_privacy)
        self.rows = [rumps.MenuItem(f"machine-{i}") for i, _ in enumerate(service.monitors)]
        self.watch = rumps.MenuItem("watch")
        self.last = rumps.MenuItem("last")
        self.backup = rumps.MenuItem("Backup failed: open the log…", callback=self.open_log)
        self.toggle = rumps.MenuItem("Pause tracking", callback=self.on_toggle)
        self.tv_now = rumps.MenuItem("Show on TV now", callback=lambda _: service.show_on_tv())
        self.tv_auto = rumps.MenuItem("Show on TV when I start moving", callback=self.on_tv_auto)
        tv = [None, self.tv_now, self.tv_auto] if service.config.tv else []
        self.menu = [self.bluetooth, *self.rows, self.watch, None, self.last,
                     rumps.MenuItem("Add new device…", callback=lambda _: self.open_page("devices#add")),
                     rumps.MenuItem("Devices…", callback=lambda _: self.open_page("devices")),
                     rumps.MenuItem("History", callback=lambda _: self.open_page("history")),
                     rumps.MenuItem("Routes", callback=lambda _: self.open_page("routes")),
                     rumps.MenuItem("Strength", callback=lambda _: self.open_page("strength")), self.backup, *tv, None, self.toggle,
                     rumps.MenuItem("Open data folder", callback=self.open_data),
                     rumps.MenuItem("Quit", callback=self.on_quit)]
        self.update = rumps.MenuItem("BodyReadout releases", callback=lambda _: subprocess.Popen(["/usr/bin/open", updates.RELEASES]))
        self.menu.add(self.update)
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
            row.title = f"{report.ICON[m.machine.kind]} {m.label}: {m.status}"
            if started:
                current = f"{report.ICON[m.machine.kind]} {report.clock(time.time() - started)}"
        self.watch._menuitem.setHidden_(not watch)
        if watch:
            status = "connected over Wi-Fi" if self.service.on_wifi() else watch.status
            self.watch.title = f"❤️ Heart rate: {'waiting for a workout' if status == 'paused' else status}"
        if not self.service.monitors:
            current = "⚠️"
        paused = self.service.is_paused()
        failing = any(m.failing for m in self.service.monitors)
        self.title = "⚠️" if denied or failing or self.service.backup_failed else "⏸" if paused else current or "🏋️"
        self.backup._menuitem.setHidden_(not self.service.backup_failed)
        self.tv_auto.state = self.service.tv_auto()
        self.toggle.title = "Resume tracking" if paused else "Pause tracking (3 hours)"
        recent = self.last_workout()
        self.last.title = f"Last: {report.line(recent[0])}" if recent else "No workouts yet"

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
        subprocess.run(["/usr/bin/open", f"http://localhost:{self.service.config.web_port}/{name}"], check=False)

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
