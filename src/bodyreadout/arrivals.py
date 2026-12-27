"""Says that something new arrived, and when it was measured. Never what it says. Also whether a workout is running.

Versions come from the content of the stored records, not from file dates: the phone saves the same files again
every hour, and that is not news. Reads only, and keeps nothing on disk.
"""
import csv
import hashlib
import json
from contextlib import closing
from datetime import datetime

from . import coach, glucose, live, pressure, ring, watch, weight
from .config import data_dir

NIGHT = 3600  # seconds; shorter night recordings are tests
_files = {}  # (path, reader): (size, modified, what was found), so unchanged files are read once


def _home():
    return watch.FOLDER.parent


def _once(path, read):
    """read(path), or None if it can't be read. Remembered until the file changes."""
    try:
        s = path.stat()
        known = _files.get((path, read))
        if known is None or known[:2] != (s.st_size, s.st_mtime_ns):
            known = _files[path, read] = (s.st_size, s.st_mtime_ns, read(path))
        return known[2]
    except (OSError, EOFError, ValueError, KeyError, TypeError, AttributeError, IndexError):
        return None


def _digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _document(path):
    """The records and the latest time in them. When the phone last looked is left out: it changes every hour."""
    d = json.loads(path.read_text())
    times = [v / 1000 for row in d["records"] for v in row if type(v) is int and v > 1_500_000_000_000]
    return ([path.name, {k: v for k, v in d.items() if k not in ("start", "end")}], max(times)) if times else None


def _ring(path):
    r = ring.parse(path.read_bytes(), path.name)
    return [path.name, _digest(path)], r["start"] + len(r["rows"])


def _tail(path):
    """Mode, time of the last reading, seconds since the start, and whether the recording ended here."""
    meta, body = watch._part(path)
    rows = [line.split(maxsplit=2) for line in body.splitlines()]
    last = max(int(r[0]) for r in rows) / 1e9
    return meta["mode"], meta["epoch_ms"] / 1000 + last, last, any(r[1] == "-2" for r in rows)


def _recordings():
    for folder in sorted(watch.FOLDER.iterdir()) if watch.FOLDER.is_dir() else ():
        parts = sorted(folder.glob("*.gz")) if folder.is_dir() else []
        tail = next((t for p in reversed(parts) if (t := _once(p, _tail))), None)
        if tail:
            yield [folder.name, [[p.name, _once(p, _digest)] for p in parts]], *tail


def _database():
    """(finished workouts, sleep and recovery sent by the phone), each as a list of (record, time)."""
    path = data_dir() / "workouts.db"
    if not path.exists():
        return [], []
    with closing(live.connect(path)) as db:
        workouts = [(["workout", *w], w["ended_at"]) for w in db.execute("SELECT * FROM workouts WHERE ended_at IS NOT NULL ORDER BY id")]
        for s in db.execute("SELECT * FROM strength_sessions WHERE ended_at IS NOT NULL ORDER BY id").fetchall():
            sets = [list(r) for r in db.execute("SELECT * FROM strength_sets WHERE session_id = ? ORDER BY n", (s["id"],))]
            if sets:
                workouts.append((["strength", *s, sets], s["ended_at"]))
        slept = [(["sleep", *r], r["ended_at"]) for r in db.execute("SELECT * FROM sleep ORDER BY id")]
        slept += [(["health", *r], r["t"]) for r in db.execute("SELECT * FROM health ORDER BY kind, t")]
    return workouts, slept


def _night(recordings, slept):
    """Sleep results. Snoring is left out: the phone sends it all night long, and it is there before the sleep stages."""
    out = slept + [(record, at) for record, mode, at, length, ended in recordings if mode == "night" and ended and length >= NIGHT]
    for folder in ("health", "oxygen"):
        for p in sorted((_home() / folder).glob("*.json")):
            if not p.name.endswith(("-check.json", "-spot.json")) and (d := _once(p, _document)):
                out.append(([folder, *d[0]], d[1]))
    out += [(["ring", *d[0]], d[1]) for p in sorted((_home() / "ring").glob("*.bin")) if (d := _once(p, _ring))]
    try:
        with open(data_dir() / "morning-notes.csv", newline="") as f:
            out += [(["note", *row], 0) for row in csv.reader(f)]
    except FileNotFoundError:
        pass
    return out


def workout_now(now=None):
    """The same rule as the coach's signal: running from the first 20 seconds of movement, and through short pauses."""
    return "running" if coach.signal(now)["active"] else "ended"


def current(now=None):
    """Every kind of record, and the one state. "workout" is the finished ones, "workout_now" is whether one is running."""
    return records() | {"workout_now": {"value": workout_now(now)}}


def records():
    """{kind: {"version", "measured_until"}} for every kind that has data."""
    recordings, (workouts, slept) = list(_recordings()), _database()
    found = {"night": _night(recordings, slept), "watch_recording": [(record, at) for record, _, at, *_ in recordings], "workout": workouts}
    for kind, module in (("blood_pressure", pressure), ("blood_sugar", glucose), ("weight", weight)):
        found[kind] = [(r, r["at"] / 1000) for r in module.readings(_home() / module.__name__.rsplit(".", 1)[1])[0]]
    return {kind: {"version": hashlib.sha256(json.dumps([r for r, _ in rows], sort_keys=True).encode()).hexdigest()[:32],
                   "measured_until": datetime.fromtimestamp(until).astimezone().isoformat(timespec="seconds")}
            for kind, rows in sorted(found.items()) if (until := max((t for _, t in rows), default=0))}


def stamp():
    """Cheap to compare: changes whenever a file that matters was touched."""
    paths = [data_dir() / n for n in ("workouts.db", "workouts.db-wal", "morning-notes.csv")]
    for name in ("health", "oxygen", "ring", "pressure", "glucose", "weight"):
        paths += (_home() / name).glob("*.*")
    paths += watch.FOLDER.glob("*/*.gz")
    out = []
    for p in paths:
        try:
            s = p.stat()
        except OSError:
            continue
        out.append((str(p), s.st_size, s.st_mtime_ns))
    return sorted(out)
