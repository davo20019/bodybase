"""Optional private desktop link for the phone host. Run with --help for setup."""

import argparse
import asyncio
from contextlib import closing, ExitStack
import getpass
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import io
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import sqlite3
import ssl
import subprocess
import sys
import tempfile
import threading
import time

from bodyreadout import config, home_delivery as delivery
from pulse_insights.platform_io import data_path, lock, private_dir, sync_dir
import history_exchange as exchange
import phone_archive as archive
import wifi_receiver

PORT = 18775
LIMIT = 64 * 1024**3


def publish(path, data):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
        tmp = Path(f.name)
        try:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
            f.close()
            os.replace(tmp, path)
            sync_dir(path.parent)
        finally:
            f.close()
            tmp.unlink(missing_ok=True)


def file_digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def create(folder, tracker, health, password=None, *, transfer_version=None):
    """A verified seed is optional for an already independent phone."""
    if folder.exists():
        raise ValueError("A link already exists. Reuse it with serve.")
    with tempfile.TemporaryDirectory(dir=folder.parent) as temp:
        stage = private_dir(Path(temp) / "link")
        if password is not None:
            with (stage / "start.brh").open("x+b") as stream:
                count = archive.export(health, tracker / "workouts.db", stream, password)
                stream.flush()
                os.fsync(stream.fileno())
                stream.seek(0)
                if archive.verify(stream, password, stage) != count:
                    raise ValueError("Incomplete desktop snapshot")
        if transfer_version is not None:
            publish(stage / "one-time", transfer_version)
        delivery.initialize(stage / "recorder.db")
        publish(stage / "assigned.json", b"[]")
        wifi_receiver.credentials(stage)
        stage.rename(folder)
        sync_dir(folder.parent)


def selected(folder, tracker, *, review=False):
    from bodyreadout import devices

    settings = config.load(tracker / "config.toml") if (tracker / "config.toml").exists() else config.Config()
    pool = devices.load(tracker / "devices.json", dict(devices.configured(settings)))
    assigned = json.loads((folder / "assigned.json").read_bytes())
    if not review and not all(k in pool and pool[k].enabled for k in assigned):
        raise ValueError("Equipment changed. Review assignments before recording.")
    return settings, pool, assigned


def assign(folder, tracker):
    _, pool, assigned = selected(folder, tracker, review=True)
    if delivery.next_session(folder / "recorder.db", final=True):
        raise ValueError("Deliver pending workouts before changing assignments.")
    keys = [k for k, d in pool.items() if d.enabled]
    print("Stop the other recorder first. Match names locally. Unselected devices stay off on this computer.")
    for i, key in enumerate(keys, 1):
        print(i, pool[key].label, pool[key].machine.kind, "· desktop" if key in assigned else "· off")
    numbers = {
        int(n)
        for n in input(
            "Numbers to record on this computer, separated by spaces (empty disables all): "
        ).split()
    }
    if not numbers.issubset(range(1, len(keys) + 1)):
        raise ValueError("Unknown equipment")
    if input("Type ASSIGN after disabling the same equipment on the phone: ") == "ASSIGN":
        publish(folder / "assigned.json", json.dumps([keys[i - 1] for i in sorted(numbers)]).encode())


async def record(folder, tracker):
    """Use the existing read-only BLE monitors. No desktop journal, watch or network control surface."""
    from bodyreadout.service import Service
    from bodyreadout.store import Store

    settings, pool, assigned = selected(folder, tracker)
    if not assigned:
        raise ValueError("Assign desktop equipment first.")
    recorder = Service(config.Config(weight_kg=settings.weight_kg), folder / "recorder.db")
    recorder.manager.devices = {k: pool[k] for k in assigned}
    recorder.pulse_file = folder / "unused"
    recorder.store = Store(recorder.db_path)
    try:
        recorder.sync_devices()
        await recorder._ticks()
    finally:
        for task in recorder.tasks.values():
            task.cancel()
        await asyncio.gather(*recorder.tasks.values(), return_exceptions=True)
        recorder.store.db.close()


class Link:
    def __init__(self, folder, *, returning=False):
        self.folder = folder
        self.db = folder / "recorder.db"
        self.returning = returning
        self.transfer_only = (folder / "one-time").is_file()
        self.mutex = threading.Lock()
        self.code = None
        self.expiry = 0
        self.attempts = 0

    def current_snapshot(self):
        if not self.transfer_only:
            return True
        return (self.folder / "one-time").read_bytes() == source_version(
            self.folder.parent, data_path("pulse")
        )

    def invite(self):
        if (self.folder / "peer").exists():
            raise ValueError("Already paired. Revoke the previous phone before pairing again.")
        self.code = f"{secrets.randbelow(10**8):08d}"
        self.expiry = time.monotonic() + 120
        self.attempts = 0
        return self.code

    def pair(self, code):
        if (
            not self.code
            or self.attempts >= 6
            or time.monotonic() >= self.expiry
            or (self.folder / "peer").exists()
        ):
            raise ValueError("No active invitation")
        self.attempts += 1
        if not secrets.compare_digest(code, self.code.encode()):
            raise ValueError("Invalid invitation")
        self.code = None
        token = secrets.token_hex(32)
        publish(self.folder / "peer", token.encode())
        return token

    def authorized(self, token):
        path = self.folder / "peer"
        return path.is_file() and secrets.compare_digest(path.read_bytes(), token)

    def upload(self, stream, size, digest, final):
        if (self.folder / "start.brh").exists() and not (self.folder / "adopted").exists():
            raise ValueError("Finish migrating this phone first")
        if not 0 < size <= LIMIT or not re.fullmatch("[0-9a-f]{64}", digest):
            raise ValueError("Bad upload")
        folder = self.folder
        if final and (not self.returning or delivery.next_session(self.db, final=True)):
            raise ValueError("Stop the recorder and drain its queue before returning")
        if (folder / "return.brh").exists():
            raise ValueError("A return is already staged")
        if not final and self.returning:
            raise ValueError("Only a user-confirmed final backup is accepted now")
        if shutil.disk_usage(folder).free < size + 20_000_000:
            raise ValueError("Insufficient space")
        with tempfile.NamedTemporaryFile(dir=folder, delete=False) as f:
            temp = Path(f.name)
            try:
                remaining = size
                h = hashlib.sha256()
                while remaining:
                    chunk = stream.read(min(archive.CHUNK, remaining))
                    if not chunk or (remaining == size and not chunk.startswith(archive.MAGIC)):
                        raise ValueError("Invalid archive")
                    f.write(chunk)
                    h.update(chunk)
                    remaining -= len(chunk)
                if h.hexdigest() != digest:
                    raise ValueError("Incomplete upload")
                f.flush()
                os.fsync(f.fileno())
                f.close()
                if final:
                    target = folder / "return.brh"
                else:
                    target = folder / f"backup-{time.time_ns()}.brh"
                os.replace(temp, target)
                sync_dir(folder)
                if not final:
                    for old in sorted(folder.glob("backup-*.brh"))[:-3]:
                        old.unlink()
                return {"digest": digest}
            finally:
                # Invalid uploads also need to release the Windows handle before removal.
                f.close()
                temp.unlink(missing_ok=True)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def handle(self):
        self.connection.settimeout(45)
        super().handle()

    def reply(self, body):
        data = json.dumps(body).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        link = self.server.link
        folder = link.folder
        try:
            with link.mutex:
                size = int(self.headers["Content-Length"])
                if self.path == "/pair" and size == 8:
                    return self.reply(
                        dict(
                            token=link.pair(self.rfile.read(8)),
                            seed=(folder / "start.brh").is_file() and not (folder / "adopted").exists(),
                            transfer_only=link.transfer_only,
                        )
                    )
                if not link.authorized(self.headers.get("X-Phone-Link", "").encode()):
                    raise ValueError
                if link.transfer_only and self.path not in ("/seed", "/adopt"):
                    raise ValueError
                if self.path in ("/backup", "/return"):
                    return self.reply(
                        link.upload(
                            self.rfile, size, self.headers.get("X-Digest", ""), self.path == "/return"
                        )
                    )
                if not 0 <= size <= 256:
                    raise ValueError
                if (
                    self.path in ("/seed", "/adopt")
                    and not (folder / "adopted").exists()
                    and not link.current_snapshot()
                ):
                    raise ValueError("Desktop history changed")
                if self.path == "/seed" and not (folder / "adopted").exists():
                    with (folder / "start.brh").open("rb") as f:
                        self.send_response(200)
                        self.send_header("Content-Length", str(os.fstat(f.fileno()).st_size))
                        self.end_headers()
                        shutil.copyfileobj(f, self.wfile, archive.CHUNK)
                    return
                if self.path == "/adopt":
                    digest = self.rfile.read(size).decode("ascii")
                    if digest != file_digest(folder / "start.brh"):
                        raise ValueError
                    publish(folder / "adopted", digest.encode())
                    return self.reply({"adopted": True})
                if (folder / "start.brh").exists() and not (folder / "adopted").exists():
                    raise ValueError
                if self.path == "/next":
                    payload = delivery.next_session(link.db, final=link.returning)
                    return self.reply(
                        {
                            "session": payload.decode() if payload else None,
                            "returning": link.returning,
                            "staged": (folder / "return.brh").exists(),
                        }
                    )
                if self.path == "/ack":
                    ack = json.loads(self.rfile.read(size))
                    delivery.acknowledge(link.db, ack["id"], ack["digest"])
                    return self.reply({"accepted": True})
                raise ValueError
        except (OSError, ValueError, KeyError, TypeError, sqlite3.Error):
            self.send_error(409, "Transfer refused")


class Server(ThreadingHTTPServer):
    def get_request(self):
        sock, addr = super().get_request()
        sock.settimeout(5)
        try:
            return self.ctx.wrap_socket(sock, server_side=True), addr
        except Exception:
            sock.close()
            raise

    def handle_error(self, *args):
        pass


def server(link, ip, port=PORT):
    pem, cert, _ = wifi_receiver.credentials(link.folder)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(pem)
    srv = Server((ip, port), Handler)
    srv.link, srv.ctx = link, ctx
    return srv, cert


def rollback(folder, tracker, health, final_password, seed_password=None):
    """Publish to a new profile only after re-reading both histories and checking the outbox."""
    final = folder / "return.brh"
    target = folder / "desktop"
    if target.exists():
        raise ValueError("Desktop profile already exists. Keep it intact.")
    with tempfile.TemporaryDirectory(dir=folder) as directory, ExitStack() as stack:
        tmp = Path(directory)
        staged = tmp / "ready"
        seed = folder / "start.brh"
        if seed.exists():
            # Three-way merge is confined to cutover so old desktop changes never overwrite phone edits.
            if not (folder / "adopted").is_file() or (folder / "adopted").read_text() != file_digest(seed):
                raise ValueError("Unconfirmed migration")
            current = stack.enter_context(tempfile.TemporaryFile(dir=tmp))
            archive.export(health, tracker / "workouts.db", current, final_password)
            current.seek(0)
            inputs = [
                (stack.enter_context(seed.open("rb")), seed_password),
                (stack.enter_context(final.open("rb")), final_password),
                (current, final_password),
            ]
            merged = stack.enter_context(tempfile.TemporaryFile(dir=tmp))
            exchange.reconcile(inputs, merged, final_password, tmp)
            merged.seek(0)
            archive.restore(merged, final_password, staged)
        else:
            with final.open("rb") as f:
                archive.restore(f, final_password, staged)
        delivery.verify_delivery(folder / "recorder.db", exchange.db_path(staged))
        # Preserve the original local equipment registry without sending addresses to the phone.
        if seed.exists():
            settings, _, _ = selected(folder, tracker, review=True)
            conf = staged / "tracker/config.toml"
            local = archive.settings(conf.read_bytes() if conf.exists() else b"").decode()
            if settings.heart_rate:
                local += "heart_rate = " + json.dumps(settings.heart_rate, ensure_ascii=False) + "\n"
            for m in settings.machines:
                local += f"[[machines]]\nkind = {json.dumps(m.kind)}\nname = {json.dumps(m.name, ensure_ascii=False)}\nresistance_scale = {m.resistance_scale}\n"
            publish(conf, local.encode())
            config.load(conf)
            if settings.tv or settings.backup_folder or settings.web_port != config.Config().web_port:
                extras = f"web_port = {settings.web_port}\n"
                if settings.tv:
                    extras += "tv = " + json.dumps(settings.tv, ensure_ascii=False) + "\n"
                if settings.backup_folder:
                    extras += (
                        "backup_folder = "
                        + json.dumps(str(settings.backup_folder), ensure_ascii=False)
                        + "\n"
                    )
                publish(conf, (extras + local).encode())
                config.load(conf)
            if (tracker / "devices.json").exists():
                publish(staged / "tracker/devices.json", (tracker / "devices.json").read_bytes())
        fingerprint = exchange.fingerprint(staged)
        # Keep an independent, encrypted recovery point for the combined desktop profile.
        with (staged / "verified.brh").open("x+b") as stream:
            count = archive.export(staged / "health", exchange.db_path(staged), stream, final_password)
            stream.flush()
            os.fsync(stream.fileno())
            stream.seek(0)
            archive.restore(stream, final_password, tmp / "check")
        if exchange.fingerprint(tmp / "check") != fingerprint:
            raise ValueError("Rollback verification failed")
        staged.rename(target)
        sync_dir(folder)
        return count


def invitation_image(ip, cert):
    import host
    import qrcode

    image = io.BytesIO()
    qrcode.make(host.descriptor(ip, cert)).save(image, "PNG")
    return image.getvalue()


def show_invitation(link, ip, cert, *, preview=False):
    path = link.folder / "pair.png"
    publish(path, invitation_image(ip, cert))
    with link.mutex:
        if preview and (link.folder / "peer").exists():
            return
        code = link.invite()
    print("On your phone tap Scan computer code. Point the camera at the QR image on this computer.")
    print("Enter this eight-digit code on the phone within two minutes:", code)
    if preview and subprocess.run(["/usr/bin/open", "-a", "Preview", str(path)]).returncode == 0:
        return
    print("Open this QR image on your computer:", path)


def serve(folder, tracker, args):
    import host

    ip = host.address(args.address)
    if (folder / "return.brh").exists() or (folder / "desktop").exists():
        raise ValueError("Return staged. Finish rollback or cancel the staged return.")
    if args.record and (
        not (folder / "peer").is_file()
        or ((folder / "start.brh").exists() and not (folder / "adopted").exists())
    ):
        raise ValueError("Finish phone setup before recording.")
    link = Link(folder, returning=args.returning)
    srv, cert = server(link, ip)
    with srv:
        if args.pair:
            show_invitation(link, ip, cert)
        elif not (folder / "peer").exists():
            raise ValueError("Use --pair to connect a phone first")
        print("Desktop link open. Keep this window open. Press Ctrl+C to stop.")
        if args.record:
            thread = threading.Thread(target=srv.serve_forever, daemon=True)
            thread.start()
            try:
                asyncio.run(record(folder, tracker))
            finally:
                srv.shutdown()
                thread.join()
        else:
            srv.serve_forever()


def stop_receivers():
    """Unload just the current user's BodyReadout jobs for this login, after explicit consent."""
    for suffix in ("morning", "overnight", "nightaudio"):
        label = "io.github.davo20019.bodyreadout." + suffix
        if subprocess.run(["/bin/launchctl", "list", label], capture_output=True).returncode == 0:
            target = f"gui/{os.getuid()}/{label}"
            if subprocess.run(["/bin/launchctl", "bootout", target], capture_output=True).returncode:
                raise SystemExit("Could not stop the BodyReadout " + suffix + " job. Close it and retry.")
    for port in (18772, 18773):
        for _ in range(20):
            check = subprocess.run(
                ["/usr/sbin/lsof", "-nP", f"-iTCP:{port}", "-sTCP:LISTEN", "-t"], capture_output=True
            )
            if check.returncode == 1 and not check.stdout and not check.stderr:
                break
            time.sleep(0.25)
        else:
            raise SystemExit("Close the remaining watch or phone receiver before trying again.")


def source_version(tracker, health):
    """Detect a stale snapshot if a writer restarted between transfer attempts."""
    db = tracker / "workouts.db"
    entries = archive.inventory(health, db)
    for path in (db, tracker / "workouts.db-wal"):
        if path.is_file() and path.stat().st_size:
            stat = path.stat()
            entries[path] = (stat.st_ino, stat.st_size, stat.st_mtime_ns)
    return hashlib.sha256(repr(sorted(entries.items())).encode()).hexdigest().encode()


def finish_transfer(link):
    with link.mutex:
        folder = link.folder
        if not (folder / "adopted").is_file():
            raise ValueError("Waiting for the phone to confirm the import")
        (folder / "peer").unlink(missing_ok=True)
        (folder / "one-time").unlink(missing_ok=True)
        sync_dir(folder)


def guide_transfer(link, ip, cert):
    folder = link.folder
    while not (folder / "peer").exists() and not (folder / "adopted").exists():
        show_invitation(link, ip, cert, preview=True)
        input("Press Return after pairing, or to get a new code if it expired. ")
    if not (folder / "adopted").exists():
        print("Keep this window open. On the phone tap Import desktop history.")
        print("Enter the migration passphrase you chose on this Mac. Wait for the phone to finish.")
    else:
        print("Your Mac received the transfer receipt. If the phone still offers Import, retry it now.")
    while True:
        input("Once the phone shows your Dashboard, press Return here to check the transfer. ")
        with link.mutex:
            if (folder / "adopted").is_file():
                break
        if not link.current_snapshot():
            raise SystemExit("Mac history changed. Keep both copies and reconcile before switching.")
        print("No confirmation yet. If the phone reports an interruption, retry Import desktop history.")
    print("The phone acknowledged the verified archive. Check your history on the phone.")
    print("If Phone server shows Computer linked, choose Manage computer link → Disconnect computer.")
    print("This keeps the history you imported. If it already says Phone only, you're ready.")
    if input("When the phone shows Phone only, type DONE to revoke this transfer link. ").strip() == "DONE":
        finish_transfer(link)
        print("Transfer link closed. Keep the original Mac files and passphrase for recovery.")
        print("Pair your watch to the phone separately before recording. Keep Mac collectors stopped.")
    else:
        print("The transfer link has not been revoked. Reopen this command to finish.")


def tracker_busy(tracker):
    with closing(sqlite3.connect((tracker / "workouts.db").as_uri() + "?mode=ro", uri=True)) as db:
        if db.execute(
            "SELECT 1 FROM workouts WHERE ended_at IS NULL OR ended_at > ? LIMIT 1",
            (time.time() - delivery.RECOVERY_WAIT,),
        ).fetchone():
            return True
        if db.execute(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='strength_sessions'"
        ).fetchone():
            return (
                db.execute("SELECT 1 FROM strength_sessions WHERE ended_at IS NULL LIMIT 1").fetchone()
                is not None
            )
        return False


def quit_mac_apps():
    from AppKit import NSRunningApplication
    from Foundation import NSDate, NSRunLoop

    apps = []
    for bundle in ("io.github.davo20019.bodyreadout-dashboard", "io.github.davo20019.bodyreadout"):
        apps.extend(NSRunningApplication.runningApplicationsWithBundleIdentifier_(bundle))
    if "--transfer-worker" in sys.argv:
        # The transfer window and its worker are inside the same app as the tracker.
        apps = [app for app in apps if app.processIdentifier() not in {os.getpid(), os.getppid()}]
    for app in apps:
        app.terminate()

    def closed():
        # This worker has no AppKit event loop of its own.
        NSRunLoop.currentRunLoop().runUntilDate_(NSDate.dateWithTimeIntervalSinceNow_(0.05))
        return all(app.isTerminated() for app in apps)

    return closed


def wait_for_tracker(tracker, guard, retry=None):
    retry = retry or input
    while tracker_busy(tracker):
        retry("Finish the workout and wait for recovery to end. Press Return to check again. ")
    closed = quit_mac_apps()
    while True:
        for _ in range(30):
            if closed():
                try:
                    lock(guard, wait=False)
                    return
                except BlockingIOError:
                    pass
            time.sleep(0.2)
        retry(
            "BodyReadout is still open. Choose Quit from the 🏋️ menu in the Mac menu bar, "
            "close the dashboard and press Return to retry. "
        )


def migration_address(folder, tracker, health):
    import host

    if sys.platform != "darwin" or any(
        os.environ.get(k) for k in ("BODYREADOUT_HOME", "BODYREADOUT_HEALTH_HOME")
    ):
        raise SystemExit(
            "Use this shortcut with the regular Mac profile. Use prepare and serve for other profiles."
        )
    if folder.is_symlink() or (folder.exists() and not (folder / "one-time").is_file()):
        raise SystemExit(
            "An existing computer link was found. Check its status before creating a new transfer."
        )
    if not (health / "address").is_file() or not (tracker / "workouts.db").is_file():
        raise SystemExit("No paired Mac history found. Check the BodyReadout installation.")
    return host.address((health / "address").read_text().strip())


def migrate(folder, tracker, health, desktop_guard):
    ip = migration_address(folder, tracker, health)
    print("This copies confirmed history and leaves the originals on the Mac.")
    print("The phone needs empty local history. Device pairings and pending uploads stay behind.")
    print("This will stop this login’s BodyReadout phone, watch and morning jobs, even if interrupted.")
    print("Keep recordings stopped until you finish. Reopen this command to resume.")
    print("BodyReadout and its dashboard will quit before the transfer.")
    while True:
        choice = input("Type MOVE and press Return to continue, or press Control-C to cancel. ").strip()
        if choice.upper() == "MOVE":
            break
    password = None
    if not folder.exists():
        print("Keep this passphrase for the phone. Nothing will appear as you type.")
        while True:
            password = getpass.getpass("Choose a migration passphrase (12+ characters): ")
            if len(password) >= 12 and password == getpass.getpass("Repeat passphrase: "):
                break
            print("Use at least 12 characters and enter the same passphrase twice.")
    run_transfer(folder, tracker, health, desktop_guard, ip, password, guide_transfer)


def run_transfer(folder, tracker, health, desktop_guard, ip, password, guide, *, retry=None, progress=print):
    wait_for_tracker(tracker, desktop_guard, retry)
    stop_receivers()
    if password is not None:
        progress("Creating and verifying the encrypted history. This may take several minutes.")
        version = source_version(tracker, health)
        create(folder, tracker, health, password, transfer_version=version)
    link = Link(folder)
    if not (folder / "adopted").exists() and not link.current_snapshot():
        raise SystemExit(
            "Mac history has changed since preparation. Keep both copies and reconcile before switching."
        )
    try:
        srv, cert = server(link, ip)
    except OSError:
        raise SystemExit("Cannot open the transfer on the saved address. Check your home Wi-Fi and retry.")
    with srv:
        thread = threading.Thread(target=srv.serve_forever, daemon=True)
        thread.start()
        try:
            guide(link, ip, cert)
        finally:
            srv.shutdown()
            thread.join()


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("migrate", help="Guide a one-time move from this Mac to the phone")
    init = sub.add_parser("prepare", help="Create and verify a migration snapshot between sessions")
    init.add_argument(
        "--phone-only",
        action="store_true",
        help="Start from an independent phone without importing this computer",
    )
    sub.add_parser("assign", help="Choose machines this computer will record")
    run = sub.add_parser("serve", help="Connect the phone over local Wi-Fi")
    run.add_argument("--address", required=True, help="Private IPv4 address on this computer")
    mode = run.add_mutually_exclusive_group()
    mode.add_argument("--pair", action="store_true")
    mode.add_argument("--record", action="store_true")
    mode.add_argument(
        "--returning", action="store_true", help="Stop recording and allow the phone to send a final snapshot"
    )
    sub.add_parser("rollback", help="Return to desktop mode in a new verified local profile")
    sub.add_parser("cancel-return", help="Keep the phone primary, preserving the staged backup")
    sub.add_parser("revoke", help="Remove the linked phone's authorization")
    sub.add_parser("status", help="Check pairing, pending sessions and backups")
    start = sub.add_parser("desktop", help="Run the tracker or a command in the restored desktop profile")
    start.add_argument(
        "args",
        nargs=argparse.REMAINDER,
        help="run (default), app for the Mac menu bar, host for receivers, or an existing BodyReadout command",
    )
    args = parser.parse_args()
    tracker, health = private_dir(data_path("tracker")), data_path("pulse")
    folder = tracker / "phone-link"
    with ExitStack() as scope, (tracker / ".phone-link.lock").open("a+b") as guard:
        if args.command not in {"status", "desktop"}:
            try:
                lock(guard, wait=False)
            except BlockingIOError:
                parser.error("Stop the active link command with Ctrl+C first.")
        if args.command in {"prepare", "serve", "rollback", "migrate"} and not getattr(
            args, "phone_only", False
        ):
            # The menu bar app holds this lock for its lifetime. Do not race a running recorder.
            desktop_guard = scope.enter_context((tracker / "tracker.lock").open("a+b"))
            if args.command == "migrate":
                migrate(folder, tracker, health, desktop_guard)
                return
            try:
                lock(desktop_guard, wait=False)
            except BlockingIOError:
                parser.error("Quit the desktop tracker before starting the link or switching modes.")
        if args.command == "prepare":
            print(
                "Stop desktop writers and finish pending uploads. Existing history and credentials stay here."
            )
            password = None
            if not args.phone_only:
                password = getpass.getpass("Migration passphrase (12+ characters): ")
                if password != getpass.getpass("Repeat passphrase: "):
                    parser.error("Passphrases differ")
            create(folder, tracker, health, password)
            print("Ready. Run serve --address <private IPv4> --pair.")
            return
        if not folder.is_dir() or folder.is_symlink():
            parser.error("Run prepare first.")
        if args.command == "desktop":
            target = folder / "desktop"
            if not exchange.db_path(target).is_file():
                parser.error("No restored profile")
            env = dict(
                os.environ,
                BODYREADOUT_HOME=str(target / "tracker"),
                BODYREADOUT_HEALTH_HOME=str(target / "health"),
            )
            command = args.args or ["run"]
            if command[0] == "host":
                child = [str(Path(__file__).with_name("host.py")), *command[1:]]
            elif command == ["app"]:
                child = ["-c", "from bodyreadout.app import main; main()"]
            else:
                child = ["-c", "from bodyreadout.cli import main; main()", *command]
            raise SystemExit(subprocess.call([sys.executable, *child], env=env))
        if args.command == "serve":
            serve(folder, tracker, args)
        elif args.command == "assign":
            assign(folder, tracker)
        elif args.command == "revoke":
            (folder / "peer").unlink(missing_ok=True)
            sync_dir(folder)
        elif args.command == "cancel-return":
            if (folder / "desktop").exists():
                parser.error("Return already completed. Keep recording on the restored desktop.")
            (folder / "return.brh").rename(folder / f"cancelled-{time.time_ns()}.brh")
            sync_dir(folder)
        elif args.command == "rollback":
            print("Stop all collectors and desktop writers. Confirm the latest return code on your phone.")
            if input("Return code: ").strip() != file_digest(folder / "return.brh")[:12]:
                parser.error("The return code does not match")
            pw = getpass.getpass("Final backup passphrase: ")
            initial = (
                getpass.getpass("Original migration passphrase: ")
                if (folder / "start.brh").exists()
                else None
            )
            count = rollback(folder, tracker, health, pw, initial)
            print(
                count,
                "files verified. Keep the phone stopped. Re-pair accessories and run the desktop command.",
            )
        elif args.command == "status":
            print("Paired:", (folder / "peer").is_file(), "Return staged:", (folder / "return.brh").is_file())
            print("Original workspace preserved. Link files:", folder)
            with closing(sqlite3.connect(folder / "recorder.db")) as db:
                print(
                    "Sessions awaiting receipt:",
                    db.execute("""SELECT count(*) FROM workouts w LEFT JOIN
                    deliveries d ON d.workout=w.id WHERE d.receipt IS NULL""").fetchone()[0],
                )
            for backup in sorted(folder.glob("backup-*.brh")):
                print("Encrypted backup received", time.ctime(backup.stat().st_mtime))


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
    except Exception as exc:
        from cryptography.exceptions import InvalidTag

        if isinstance(exc, (InvalidTag, ValueError, sqlite3.Error, OSError)):
            sys.exit(
                str(exc)
                if isinstance(exc, exchange.Conflict)
                else "Operation stopped. Check the link, passphrases, active recordings, free space and latest verified backups."
            )
        raise
