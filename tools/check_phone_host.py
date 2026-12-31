"""Exercise the installed debug preview and its androidTest APK on a disposable emulator.

Both ends use generated records and separate temporary stores. The emulator runner
owns the private exchange directory for this test only. Never access a paired phone.
"""

import io
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import uuid

PACKAGE = "dev.loor.night.preview"
FOLDER = "cache/generated-roundtrip"


def adb(*args, data=None):
    return subprocess.check_output(["adb", "-e", *args], input=data, timeout=120)


def run_as(*args):
    return adb("exec-out", "run-as", PACKAGE, *args)


def instrument(expected):
    result = adb("shell", "am", "instrument", "-w", PACKAGE + ".test/test.generated.PhoneCheck")
    if b"INSTRUMENTATION_CODE: -1" not in result or expected not in result:
        step = next((s for s in result.splitlines() if s.startswith(b"INSTRUMENTATION_RESULT: result=")), b"")
        raise RuntimeError("Preview instrumentation failed. " + step[:120].decode(errors="replace"))


def roundtrip(workspace):
    dest = workspace / "restore"
    os.environ.update(BODYREADOUT_HOME=str(dest / "tracker"), BODYREADOUT_HEALTH_HOME=str(dest / "health"))
    sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "pulse"))
    from PIL import Image
    import history_exchange
    import phone_archive
    import phone_receiver
    import replay

    instrument(b"Generated Android history")
    secret = run_as("cat", FOLDER + "/test-pass").decode()
    raw = run_as("cat", FOLDER + "/history.brh")
    phone_archive.restore(io.BytesIO(raw), secret, dest)
    home = dest / "health"
    if len(replay.spans(home)) != 1 or replay.decrypt(
        replay.cipher(home), next((home / "audio").glob("*/*.enc"))
    ) != bytes(31200):
        raise ValueError("Replay mismatch")
    with Image.open(next((home / "meals").glob("*/photo.jpg"))) as image:
        if image.size != (80, 64):
            raise ValueError("Image mismatch")
    phone_receiver.save(
        home,
        dict(
            kind="glucose-v2",
            id=str(uuid.uuid4()),
            at=time.time_ns() // 1000000,
            revision=0,
            mg_dl=100 + 2,
            when="bedtime",
            source="manual",
        ),
    )
    pc, output = io.BytesIO(), io.BytesIO()
    phone_archive.export(home, dest / "tracker/workouts.db", pc, secret)
    pc.seek(0)
    inputs = [(io.BytesIO(raw), secret), (io.BytesIO(raw), secret), (pc, secret)]
    history_exchange.reconcile(inputs, output, secret, workspace)
    adb("shell", "-T", f'run-as {PACKAGE} sh -c "cat >{FOLDER}/returned.brh"', data=output.getvalue())
    instrument(b"Accepted matching history")
    print(
        "Android and desktop round trip passed, including replay, photo, reports, TV permissions and stale update rejection."
    )


def computer_link(workspace):
    """Only reachable through the emulator's host loopback alias."""
    import secrets
    import sqlite3
    import threading
    from bodyreadout import config
    from bodyreadout.store import Store
    import phone_link

    source = workspace / "restore"
    tracker = source / "tracker"
    link_dir = tracker / "phone-link"
    key = secrets.token_hex(18)
    phone_link.create(link_dir, tracker, source / "health", key)

    class Rehearsal(phone_link.Link):
        def upload(self, *args):
            receipt = super().upload(*args)
            self.returning = True
            return receipt

    link = Rehearsal(link_dir)
    store = Store(link.db)
    try:
        start = int(time.time()) - 7 * 86400
        wid = store.start(config.Machine("bike", "generated"), start)
        store.add(wid, start, {"speed_kmh": 12})
        store.finish(wid, start + 60, {"moving_s": 60})
    finally:
        store.db.close()
    srv, cert = phone_link.server(link, "127.0.0.1")
    with srv:
        thread = threading.Thread(target=srv.serve_forever, daemon=True)
        thread.start()
        try:
            args = "\n".join((cert, link.invite(), key)).encode()
            adb("shell", "-T", f'run-as {PACKAGE} sh -c "cat >{FOLDER}/link-test"', data=args)
            instrument(b"Verified migration and return")
        finally:
            srv.shutdown()
            thread.join()
    phone_link.rollback(link_dir, tracker, source / "health", key, key)
    desktop = link_dir / "desktop"
    with sqlite3.connect(desktop / "tracker/workouts.db") as db:
        assert db.execute("SELECT count(*) FROM workouts WHERE machine LIKE 'desktop-%'").fetchone() == (1,)
    assert (
        len(list((desktop / "health/glucose").glob("*.json")))
        == len(list((source / "health/glucose").glob("*.json"))) + 1
    )
    print("Paired migration, workout delivery, encrypted backup and desktop rollback passed.")


def main():
    if adb("shell", "getprop", "ro.kernel.qemu").strip() != b"1":
        raise RuntimeError("A disposable Android emulator is required")
    # A previous interrupted run must not be mistaken for the current input.
    if run_as("mkdir", FOLDER):
        raise RuntimeError("Test folder unavailable")
    try:
        with tempfile.TemporaryDirectory() as tmp:
            roundtrip(Path(tmp))
            computer_link(Path(tmp))
    finally:
        run_as(
            "rm",
            "-f",
            FOLDER + "/link-test",
            FOLDER + "/returned.brh",
            FOLDER + "/history.brh",
            FOLDER + "/test-pass",
        )
        run_as("rmdir", FOLDER)


if __name__ == "__main__":
    main()
