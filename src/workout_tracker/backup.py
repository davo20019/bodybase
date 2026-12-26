"""Compressed copies of the workout database, checked before they count.

Keeps the newest 14 days, plus the last copy of every month. To restore, quit
the app, gunzip a copy and put it back as workouts.db.
"""
import gzip
import logging
import os
import re
import shutil
import sqlite3
import tempfile
import time
from contextlib import closing
from pathlib import Path

log = logging.getLogger(__name__)
KEEP_DAYS = 14
NAME = re.compile(r"workouts-(\d{4}-\d{2})-\d{2}\.db\.gz")


def copies(folder):
    return sorted(p for p in Path(folder).glob("workouts-*.db.gz") if NAME.fullmatch(p.name))


def is_due(db_path, folder):
    """True if a workout was saved after the newest copy was made."""
    if not Path(db_path).exists():
        return False
    with closing(sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)) as db:
        last = db.execute("SELECT max(ended_at) FROM (SELECT ended_at FROM workouts "
                          "UNION ALL SELECT ended_at FROM strength_sessions)").fetchone()[0]
    if last is None:
        return False
    made = copies(folder)
    return not made or made[-1].stat().st_mtime < last


def check(path):
    with closing(sqlite3.connect(path)) as db:
        if (result := db.execute("PRAGMA integrity_check").fetchone()[0]) != "ok":
            raise RuntimeError(f"the copy is damaged: {result}")
        return db.execute("SELECT count(*) FROM workouts WHERE ended_at IS NOT NULL").fetchone()[0]


def make(db_path, folder, now=None):
    folder = Path(folder)
    folder.mkdir(parents=True, exist_ok=True)
    target = folder / f"workouts-{time.strftime('%Y-%m-%d', time.localtime(now))}.db.gz"
    partial = target.with_suffix(".partial")
    with tempfile.TemporaryDirectory() as tmp:
        plain, readback = Path(tmp) / "copy.db", Path(tmp) / "readback.db"
        # SQLite's own backup is safe while a workout is being recorded; copying the file isn't.
        with closing(sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)) as src, \
                closing(sqlite3.connect(plain)) as dst:
            src.backup(dst)
        try:
            with plain.open("rb") as i, gzip.open(partial, "wb") as o:
                shutil.copyfileobj(i, o)
            with gzip.open(partial, "rb") as i, readback.open("wb") as o:
                shutil.copyfileobj(i, o)
            count = check(readback)
            os.replace(partial, target)
        finally:
            partial.unlink(missing_ok=True)
    prune(folder)
    log.info("backup: %d workouts in %s", count, target)
    return target


def prune(folder):
    made = copies(folder)
    last_of_month = {NAME.fullmatch(p.name)[1]: p for p in made}.values()
    for p in made[:-KEEP_DAYS]:
        if p not in last_of_month:
            p.unlink()
