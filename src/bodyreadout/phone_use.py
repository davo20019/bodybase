"""Which phone apps were open and for how long, sent by the phone app only if its owner turns it on.

One JSON file per local day. "uses" are [app number, from, to] in ms; -1 is an app the owner hid. Nothing on the screen is recorded.
"""
import hashlib
import json
import os
import re
import sqlite3
import tempfile
import threading
import time
from contextlib import closing
from datetime import date, datetime
from pathlib import Path

from pulse_insights.platform_io import sync_dir

from . import watch
from .config import data_dir

KIND, FORGET = "phone-use-v1", "phone-use-forget-v1"
HOUR = 3_600_000
PACKAGE = re.compile(r"[A-Za-z0-9._]{1,255}")
_lock = threading.Lock()


def _is_ms(v):
    return type(v) is int and 1_500_000_000_000 <= v <= 4_000_000_000_000


def _check(d):
    if not isinstance(d, dict) or set(d) != {"kind", "day", "start", "end", "until", "unlocks", "apps", "uses"} or d["kind"] != KIND:
        raise ValueError
    if not isinstance(d["day"], str) or date.fromisoformat(d["day"]).isoformat() != d["day"]:
        raise ValueError
    start, end, until = d["start"], d["end"], d["until"]
    if not all(map(_is_ms, (start, end, until))) or not 20 * HOUR <= end - start <= 28 * HOUR or not start < until <= end:
        raise ValueError
    if type(d["unlocks"]) is not int or not 0 <= d["unlocks"] <= 20_000:
        raise ValueError
    apps, uses = d["apps"], d["uses"]
    if not isinstance(apps, list) or len(apps) > 2000 or not isinstance(uses, list) or len(uses) > 50_000:
        raise ValueError
    for a in apps:
        if (not isinstance(a, list) or len(a) != 2 or not all(isinstance(s, str) for s in a) or not PACKAGE.fullmatch(a[0])
                or not 1 <= len(a[1]) <= 100 or not a[1].isprintable()):
            raise ValueError
    if len({a[0] for a in apps}) != len(apps):
        raise ValueError
    last = start
    for u in uses:
        if not isinstance(u, list) or len(u) != 3 or not all(type(v) is int for v in u) or not -1 <= u[0] < len(apps) or not last <= u[1] < u[2] <= until:
            raise ValueError
        last = u[2]
    return d


def _write(path, d):
    with tempfile.NamedTemporaryFile(dir=path.parent, suffix=".tmp", delete=False) as f:
        tmp = Path(f.name)
        try:
            f.write(json.dumps(d, separators=(",", ":"), allow_nan=False).encode())
            f.flush()
            os.fsync(f.fileno())
            f.close()
            os.replace(tmp, path)
        finally:
            tmp.unlink(missing_ok=True)


def _files(folder):
    return sorted(p for p in folder.glob("????-??-??.json") if not p.is_symlink()) if folder.is_dir() and not folder.is_symlink() else []


PRIVACY = "usage-removals.json"


def removals(home):
    path = home / PRIVACY
    if path.is_symlink():
        raise ValueError("Linked privacy state")
    try:
        state = json.loads(path.read_bytes())
    except FileNotFoundError:
        return {}
    if not isinstance(state, dict) or any(type(v) is not int or v < 0 for v in state.values()):
        raise ValueError("Invalid privacy state")
    return state


def _masked(d, state):
    # A delayed day must never restore a deleted interval or a hidden name.
    # Whole-day unlock totals cannot be split safely across a deletion boundary.
    if d["start"] <= state.get("all", 0):
        return None
    keep = [i for i,(pkg, _) in enumerate(d["apps"])
            if d["start"] > state.get(hashlib.sha256(pkg.encode()).hexdigest(), 0)]
    if len(keep)==len(d["apps"]):
        return d
    place = {i:n for n,i in enumerate(keep)}
    return d | {"apps":[d["apps"][i] for i in keep],
                "uses":[[place.get(i,-1),a,b] for i,a,b in d["uses"]]}


def apply_removals(home, state):
    """Caller holds the write lock or owns an isolated staging directory."""
    _write(home / PRIVACY, state)
    sync_dir(home)
    folder = home / "phone-use"
    if not folder.is_dir():
        return
    for path in _files(folder):
        try:
            old = _check(json.loads(path.read_bytes()))
        except (ValueError, TypeError, KeyError):
            path.unlink()
            continue
        result = _masked(old, state)
        if result is None:
            path.unlink()
        elif result != old:
            _write(path, result)
    sync_dir(folder)


def save(home, d):
    """Keep the fullest copy of a day, or forget what the owner asked to."""
    folder = home / "phone-use"
    if folder.is_symlink():
        raise ValueError
    if isinstance(d, dict) and d.get("kind") == FORGET:
        return _forget(folder, d)
    _check(d)
    with _lock:
        d = _masked(d, removals(home))
        if d is None:
            return
        folder.mkdir(mode=0o700, exist_ok=True)
        path = folder / f"{d['day']}.json"
        if path.is_symlink():
            raise ValueError
        try:
            if json.loads(path.read_bytes())["until"] > d["until"]:
                return
        except (FileNotFoundError, ValueError, KeyError, TypeError):
            pass
        _write(path, d)
        sync_dir(folder)


def _forget(folder, d):
    """packages null deletes every day. Otherwise the time stays and the names go."""
    names = d.get("packages")
    if set(d) != {"kind", "packages"} or names is not None and (not isinstance(names, list) or not 0 < len(names) <= 2000
                                                               or not all(isinstance(n, str) and PACKAGE.fullmatch(n) for n in names)):
        raise ValueError
    with _lock:
        home = folder.parent
        state = removals(home)
        keys = ["all"] if names is None else [hashlib.sha256(pkg.encode()).hexdigest() for pkg in names]
        now = time.time_ns() // 1000000
        for key in keys:
            state[key] = max(now, state.get(key, 0))
        apply_removals(home, state)


def sleeps(home, db_path):
    """The longest measured sleep by the day it ended: (start, end) in ms. Never guessed from phone use."""
    found = []
    for path in sorted((home / "health").glob("*-stage.json")):
        try:
            asleep = [(a, b) for a, name, b in json.loads(path.read_bytes())["records"] if str(name).lower() not in ("awake", "unknown")]
            if asleep:
                found.append((min(a for a, _ in asleep), max(b for _, b in asleep)))
        except (OSError, ValueError, KeyError, TypeError):
            continue
    if db_path.exists():
        try:
            with closing(sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)) as db:
                found += [(int(a * 1000), int(b * 1000)) for a, b in db.execute("SELECT started_at, ended_at FROM sleep")]
        except sqlite3.Error:
            pass
    out = {}
    for a, b in found:
        day = datetime.fromtimestamp(b / 1000).date().isoformat()
        if b - a >= 2 * HOUR and (day not in out or b - a > out[day][1] - out[day][0]):
            out[day] = (a, b)
    return out


def _minutes(ms):
    return round(ms / 60_000)


def _top(uses, limit):
    """[(name, app)], a to b clipped by the caller."""
    total = {}
    for name, a, b in uses:
        total[name] = total.get(name, 0) + b - a
    return [{"app": n or "Hidden apps", "minutes": _minutes(ms)} for n, ms in sorted(total.items(), key=lambda x: -x[1]) if ms >= 30_000][:limit]


def report(days=14, home=None, db_path=None):
    home = home or watch.FOLDER.parent
    days = max(1, min(days, 365))
    since = time.time() * 1000 - days * 24 * HOUR
    records, bad = [], 0
    state = removals(home)
    for path in _files(home / "phone-use"):
        try:
            record = _masked(_check(json.loads(path.read_bytes())), state)
            if record is not None:
                records.append(record)
        except (OSError, ValueError, TypeError, KeyError):
            bad += 1
    out, every = [], []
    for d in records:
        uses = [(d["apps"][i][1] if i >= 0 else None, a, b) for i, a, b in d["uses"]]
        every += uses
        if d["end"] > since:
            out.append({"date": d["day"], "whole_day": d["until"] == d["end"], "minutes": _minutes(sum(b - a for _, a, b in uses)),
                        "unlocks": d["unlocks"], "apps": _top(uses, 10)})

    def part(a, b):
        """What was open from a to b, or None unless the phone reported all of it."""
        covered = sum(max(0, min(b, d["until"]) - max(a, d["start"])) for d in records)
        if covered < b - a:
            return None
        return [(n, max(a, x), min(b, y)) for n, x, y in every if x < b and y > a]
    nights = []
    for day, (a, b) in sorted(sleeps(home, db_path or data_dir() / "workouts.db").items()):
        before, during = part(a - HOUR, a), part(a, b)
        if b > since and (before is not None or during is not None):
            nights.append({"woke_on": day, "asleep_from": datetime.fromtimestamp(a / 1000).astimezone().isoformat(timespec="minutes"),
                           "woke_at": datetime.fromtimestamp(b / 1000).astimezone().isoformat(timespec="minutes"),
                           "hour_before_sleep_minutes": None if before is None else _minutes(sum(y - x for _, x, y in before)),
                           "hour_before_sleep_apps": None if before is None else _top(before, 5),
                           "during_sleep_minutes": None if during is None else _minutes(sum(y - x for _, x, y in during))})
    whole = [d["minutes"] for d in out if d["whole_day"]]
    return {"days": days, "average_minutes": round(sum(whole) / len(whole)) if whole else None, "whole_days": len(whole), "unreadable_files": bad,
            "by_day": out[::-1], "by_night": nights[::-1],
            "method": "Time an app was open on an unlocked or lit phone, from Android's own records. The home screen is left out. "
                      "Nights use measured sleep only; null means the phone or the sleep record doesn't cover it. Matching times don't show a cause."}
