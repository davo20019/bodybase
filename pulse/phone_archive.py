"""Portable history snapshots for an isolated phone or a fresh desktop workspace.

Only durable records travel. Pairings, live state, grants and derived caches stay behind.
"""
from contextlib import closing
import io
import math
import tomllib
import json
import os
from pathlib import Path, PurePosixPath
import secrets
import sqlite3
import tempfile
import time

import sys
from pulse_insights.platform_io import private_dir, sync_dir
import replay

MAGIC = b"BodyReadout-history-v1\n"
CHUNK = 1024 * 1024
FOLDERS = {"glucose", "pressure", "weight", "scale", "oxygen", "health", "observations",
           "cpap", "cpap-summaries", "phone-use", "breath-checks", "benchmarks", "awake",
           "sessions", "meals", "sound", "audio", "ring"}
FILES = {"body-profile.json", "nights.csv", "usage-removals.json"}


def allowed(name):
    p = PurePosixPath(name)
    if (p.is_absolute() or ".." in p.parts or "\\" in name or ":" in name or str(p) != name
            or any(part.startswith(".") for part in p.parts)):
        return False
    if name in FILES or name in {"workouts.db", "tracker/morning-notes.csv", "tracker/config.toml", "tracker/parents.json"}:
        return True
    if len(p.parts) < 2 or p.parts[0] not in FOLDERS:
        return False
    if p.parts[:2] == ("pressure", "continuous"):
        return len(p.parts)==3 and p.suffix==".bin" and len(p.stem)==64 and all(c in "0123456789abcdef" for c in p.stem)
    if p.parts[0] == "ring":
        return len(p.parts) == 2 and p.suffix == ".bin"
    if p.parts[0] == "audio":
        return len(p.parts) == 3 and bool(replay.NAME.fullmatch(p.name))
    if p.parts[0] == "sessions":
        return len(p.parts) == 3 and p.suffix == ".gz"
    if p.parts[0] == "meals":
        return len(p.parts) == 3 and p.name in {"meal.json","review.json","estimate.json","analysis.json",
                                                    "photo.jpg","photo-2.jpg","photo-3.jpg","photo-4.jpg"}
    return p.suffix == ".json"


def files(home):
    for name in sorted(FOLDERS | FILES):
        path = home / name
        if path.is_symlink():
            raise ValueError("Linked history")
        for item in sorted(path.rglob("*")) if path.is_dir() else [path]:
            if item.is_symlink():
                raise ValueError("Linked record")
            if item.is_file() and allowed(item.relative_to(home).as_posix()):
                yield item


def key(password, salt):
    if len(password) < 12:
        raise ValueError("Use a longer passphrase")
    if hasattr(sys, "getandroidapilevel"):
        from mobile_io import Platform
        return replay.AESGCM(bytes(Platform.derive(password.encode(), salt)))
    from cryptography.hazmat.primitives.kdf.scrypt import Scrypt
    return replay.AESGCM(Scrypt(salt=salt, length=32, n=2**15, r=8, p=1).derive(password.encode()))


def check(db):
    if db.execute("SELECT 1 FROM sqlite_master WHERE type IN ('view','trigger')").fetchone():
        raise ValueError("Unexpected database objects")
    if db.execute("PRAGMA integrity_check").fetchall() != [("ok",)] or db.execute("PRAGMA foreign_key_check").fetchone():
        raise ValueError("Incomplete database")
    if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='workouts'").fetchone():
        raise ValueError("Unexpected database")
    for table in ("workouts", "strength_sessions"):
        if db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (table,)).fetchone():
            if db.execute(f"SELECT 1 FROM {table} WHERE ended_at IS NULL LIMIT 1").fetchone():
                raise ValueError("Finish or recover active workouts before transferring history")


def settings(raw):
    """Carry training preferences. Never transfer an address, device, token or backup path."""
    from bodyreadout.strength import JOINTS
    data = tomllib.loads(raw.decode())
    units = data.get("units", "mi")
    avoid = data.get("avoid", [])
    lb = data.get("weight_lb")
    if units not in ("mi","km") or not isinstance(avoid,list) or any(v not in JOINTS for v in avoid):
        raise ValueError("Check training preferences")
    result = f"units = {json.dumps(units)}\navoid = {json.dumps(avoid)}\n"
    if lb is not None:
        if type(lb) not in (float,int) or not math.isfinite(lb) or lb <= 0:
            raise ValueError("Check configured weight")
        result += f"weight_lb = {lb}\n"
    return result.encode()


def inventory(home, database):
    paths = list(files(home))
    paths.extend(p for p in (database.parent/"config.toml",database.parent/"morning-notes.csv") if p.exists())
    result = {}
    for path in paths:
        if path.is_symlink():
            raise ValueError("Linked record")
        stat = path.stat()
        result[path] = (stat.st_ino, stat.st_size, stat.st_mtime_ns)
    return result


def export(home, database, stream, password, *, parents=None):
    """Never seal a mixed snapshot when another recorder is still writing."""
    with closing(sqlite3.connect(database.absolute().as_uri()+"?mode=ro", uri=True)) as source:
        return _snapshot(home, database, source, stream, password, parents)


def _snapshot(home, database, source, stream, password, parents):
    def version():
        return source.execute("PRAGMA data_version").fetchone()[0], inventory(home,database)
    before = version()
    salt = secrets.token_bytes(32)
    cipher = key(password, salt)
    stream.write(MAGIC + salt)
    sequence = 0

    def write(block):
        nonlocal sequence
        body = cipher.encrypt(sequence.to_bytes(12, "big"), block, MAGIC)
        stream.write(len(body).to_bytes(4, "big") + body)
        sequence += 1

    def add(name, source):
        write(json.dumps(name).encode())
        while chunk := source.read(CHUNK):
            write(chunk)
        write(b"")

    with tempfile.TemporaryDirectory(dir=database.parent) as tmp:
        copy = Path(tmp) / "workouts.db"
        with closing(sqlite3.connect(copy)) as snapshot:
            source.backup(snapshot)
            check(snapshot)
        with copy.open("rb") as f:
            add("workouts.db", f)
    count = 1
    preferences = database.parent / "config.toml"
    if preferences.is_symlink():
        raise ValueError("Linked configuration")
    if preferences.is_file():
        add("tracker/config.toml", io.BytesIO(settings(preferences.read_bytes())))
        count += 1
    if parents is not None:
        add("tracker/parents.json", io.BytesIO(json.dumps(parents).encode()))
        count += 1
    notes = database.parent / "morning-notes.csv"
    if notes.is_symlink():
        raise ValueError("Linked notes")
    if notes.is_file():
        with notes.open("rb") as f:
            add("tracker/morning-notes.csv", f)
        count += 1
    for path in files(home):
        name = path.relative_to(home).as_posix()
        if name.startswith("audio/"):
            if expired(path):
                continue
            add(name, io.BytesIO(replay.decrypt(replay.cipher(home), path)))
        else:
            with path.open("rb") as f:
                add(name, f)
        count += 1
    if version() != before:
        raise ValueError("History changed during export. Retry between recordings")
    write(json.dumps(count).encode())
    return count


def expired(path):
    at, duration, days = map(int, replay.NAME.fullmatch(path.name).groups())
    return at + duration + days * replay.DAY <= time.time_ns() // 1_000_000


def restore(stream, password, target, *, progress=None):
    """Publish only after the final authenticated record and SQLite integrity checks."""
    if target.exists() or target.is_symlink():
        raise FileExistsError("Choose a new destination")
    if stream.read(len(MAGIC)) != MAGIC:
        raise ValueError("Unknown backup")
    cipher = key(password, stream.read(32))
    sequence = 0

    def read():
        nonlocal sequence
        size = int.from_bytes(stream.read(4), "big")
        if not 16 <= size <= CHUNK + 16:
            raise ValueError("Incomplete archive")
        chunk = cipher.decrypt(sequence.to_bytes(12, "big"), stream.read(size), MAGIC)
        sequence += 1
        if progress:
            progress(stream.tell())
        return chunk

    with tempfile.TemporaryDirectory(dir=target.parent) as temp:
        stage = Path(temp) / "restored"
        home = private_dir(stage / "health")
        db = private_dir(stage / "tracker") / "workouts.db"
        seen = set()
        while True:
            name = json.loads(read())
            if type(name) is int:
                if name != len(seen) or stream.read(1) or "workouts.db" not in seen:
                    raise ValueError("Incomplete archive")
                break
            if not isinstance(name, str) or not allowed(name) or name in seen:
                raise ValueError("Unexpected record")
            seen.add(name)
            if name == "workouts.db":
                path = db
            elif name.startswith("tracker/"):
                path = stage / name
            else:
                path = home / name
            private_dir(path.parent)
            if name.startswith("audio/"):
                replay.identifier(path.parent.name)
                data = read()
                if not data or len(data)>468000 or read():
                    raise ValueError("Invalid replay")
                if not expired(path):
                    nonce = secrets.token_bytes(12)
                    block = replay.cipher(home, True).encrypt(nonce, data, name[6:].encode())
                    replay.commit(path, nonce + block)
            else:
                with os.fdopen(os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "wb") as f:
                    while block := read():
                        f.write(block)
                    f.flush()
                    os.fsync(f.fileno())
            sync_dir(path.parent)
        config = db.parent / "config.toml"
        if config.exists() and settings(config.read_bytes()) != config.read_bytes():
            raise ValueError("Unexpected configuration")
        with closing(sqlite3.connect(db)) as conn:
            conn.execute("PRAGMA trusted_schema=OFF")
            check(conn)
        from bodyreadout import phone_use
        if state := phone_use.removals(home):
            phone_use.apply_removals(home, state)
        stage.rename(target)
        sync_dir(target.parent)
        return len(seen)


def verify(stream, password, workspace):
    """Perform a complete restore to a throwaway private workspace."""
    with tempfile.TemporaryDirectory(dir=workspace) as directory:
        return restore(stream, password, Path(directory) / "history")


if __name__ == "__main__":
    import argparse
    import getpass
    from pulse_insights.platform_io import data_path
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="mode", required=True)
    save = sub.add_parser("export", help="Stop recording first. Export confirmed history only.")
    save.add_argument("archive", type=Path)
    test = sub.add_parser("verify", help="Rehearse a full restore without changing active history.")
    test.add_argument("archive", type=Path)
    load = sub.add_parser("restore", help="Write a separate workspace without changing active history.")
    load.add_argument("archive", type=Path)
    load.add_argument("destination", type=Path)
    opts = parser.parse_args()
    password = getpass.getpass("Backup passphrase (12+ characters): ")
    if opts.mode == "export":
        if getpass.getpass("Confirm passphrase: ") != password:
            parser.error("Passphrases differ")
        with os.fdopen(os.open(opts.archive, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "wb") as f:
            total = export(data_path("pulse"), data_path("tracker")/"workouts.db", f, password)
            f.flush()
            os.fsync(f.fileno())
    else:
        with opts.archive.open("rb") as f:
            if opts.mode == "verify":
                total = verify(f, password, private_dir(data_path("tracker")))
            else:
                total = restore(f, password, opts.destination)
    print(total, "history files processed. Devices and credentials stay on the original host.")
