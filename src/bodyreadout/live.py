"""What the TV page shows, worked out from the database alone."""
import sqlite3
import time

from . import routes, strength
from .sessions import END_AFTER, is_moving, summarize
from .store import PULSE_SOURCES

EFFORT = {"bike": "power_w", "treadmill": "speed_kmh", "rower": "rate_per_min", "elliptical": "speed_kmh"}  # drawn as the ridge
SPANS = (5, 10, 20, 30, 45, 60, 90, 120, 180, 240)      # minutes across the screen
POINTS = 160
STALE = 5


def connect(path):
    db = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
    db.row_factory = sqlite3.Row
    return db


def recent(db, limit=20):
    return db.execute("SELECT * FROM workouts WHERE ended_at IS NOT NULL ORDER BY started_at DESC LIMIT ?",
                      (limit,)).fetchall()


def _samples(db, workout_id):
    return db.execute("SELECT * FROM samples WHERE workout_id = ? ORDER BY t", (workout_id,)).fetchall()


def ridge(kind, rows, start, end):
    """Average effort in evenly spaced slices, as [position 0-1, value] pairs."""
    minutes = (end - start) / 60
    span = next((m for m in SPANS if m >= minutes), minutes) * 60
    slices = {}
    for r in rows:
        slices.setdefault(int((r["t"] - start) / span * POINTS), []).append(
            (r[EFFORT[kind]] or 0) if is_moving(kind, r) else 0)
    return [[round(i / POINTS, 4), round(sum(v) / len(v), 2)] for i, v in sorted(slices.items())]


def _totals(s):
    return {k: s[k] for k in ("moving_s", "distance_m", "avg_power_w", "avg_cadence_rpm", "avg_speed_kmh",
                              "avg_heart_rate", "kcal_estimate", "machine_kcal")}


def history(db, window=None):
    cols = ("id", "kind", "started_at", "moving_s", "distance_m", "avg_speed_kmh", "avg_power_w", "max_power_w",
            "avg_cadence_rpm", "max_incline_pct", "avg_heart_rate", "max_heart_rate", "kcal_estimate", "machine_kcal")
    if "avg_rate_per_min" in {c["name"] for c in db.execute("PRAGMA table_info(workouts)")}:
        cols += ("avg_rate_per_min",)
    bounds = "AND started_at >= ? AND started_at < ?" if window else ""
    rows = [dict(w) for w in db.execute(f"SELECT {', '.join(cols)} FROM workouts WHERE ended_at IS NOT NULL "
                                        f"{bounds} ORDER BY started_at DESC", window or ())]
    return sorted(rows + strength.history(db, window), key=lambda w: -w["started_at"])


def pulse_sources(db, *, workout_id=None, since=0):
    """Initial source and changes for completed workouts. Older histories have no attribution."""
    if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='workout_pulse_sources'").fetchone():
        return {}
    where, arg = ("w.id=?", workout_id) if workout_id is not None else ("w.started_at>?", since)
    events = {}
    for wid, stamp, source in db.execute(
            "SELECT w.id,p.timestamp_ms,p.source FROM workout_pulse_sources p JOIN workouts w ON w.id=p.workout_id "
            f"WHERE w.ended_at IS NOT NULL AND {where} ORDER BY p.workout_id,p.timestamp_ms", (arg,)):
        if source in PULSE_SOURCES and type(stamp) is int:
            events.setdefault(wid, []).append(dict(timestamp_ms=stamp, source=source))
    return events


def detail(db, workout_id):
    w = db.execute("SELECT * FROM workouts WHERE id = ? AND ended_at IS NOT NULL", (workout_id,)).fetchone()
    if w is None:
        return None
    rows = [r for r in _samples(db, w["id"]) if r["t"] <= w["ended_at"]]
    result = {"ridge": ridge(w["kind"], rows, w["started_at"], w["ended_at"])}
    if changes := pulse_sources(db, workout_id=workout_id).get(workout_id):
        result["heart_rate_sources"] = changes
    return result


def current(db, now):
    """The workout in progress with its samples, or None."""
    best = None
    for w in db.execute("SELECT * FROM workouts WHERE ended_at IS NULL"):
        rows = _samples(db, w["id"])
        moved = [r["t"] for r in rows if is_moving(w["kind"], r)]
        if moved and now - moved[-1] <= END_AFTER[w["kind"]] and (best is None or moved[-1] > best[2]):
            best = (w, rows, moved[-1])
    if best is None:
        return None
    w, rows, last_moving = best
    return {"id": w["id"], "kind": w["kind"], "started_at": w["started_at"], "rows": rows, "last_moving": last_moving, "summary": summarize(w["kind"], rows)}


def latest_metrics(rows, now):
    """A single machine sample with the same freshness rule for the screen and assistant."""
    latest = rows[-1]
    fresh = 0 <= now - latest["t"] <= STALE
    return {k: latest[k] if fresh else None for k in
            ("speed_kmh", "cadence_rpm", "power_w", "resistance", "incline_pct", "heart_rate", "rate_per_min") if k in latest.keys()}


def _live(db, now, weight_kg):
    from . import coach
    w = current(db, now)
    if w is None:
        return None
    rows, last_moving = w["rows"], w["last_moving"]
    idle = now - last_moving
    return {
        "kind": w["kind"], "started_at": w["started_at"],
        "now": latest_metrics(rows, now),
        "saves_in": round(END_AFTER[w["kind"]] - idle) if idle > STALE else None,
        **_totals(summarize(w["kind"], rows, weight_kg)),
        "ridge": ridge(w["kind"], rows, w["started_at"], rows[-1]["t"]),
        "coach": coach.line(w, now),
    }


def live_distance(db, kind, now=None):
    w = _live(db, now or time.time(), None)
    return w["distance_m"] if w and w["kind"] == kind else 0


def state(db, now=None, weight_kg=None):
    now = now or time.time()
    out = {"live": _live(db, now, weight_kg), "last": None}
    if out["live"]:
        out["live"]["route"] = routes.current(db, out["live"]["kind"], out["live"]["distance_m"])
        return out
    current = strength.state(db, now)
    if current["active"]:
        return out | {"strength": current}
    w = db.execute("SELECT * FROM workouts WHERE ended_at IS NOT NULL ORDER BY ended_at DESC LIMIT 1").fetchone()
    if w:
        rows = [r for r in _samples(db, w["id"]) if r["t"] <= w["ended_at"]]
        out["last"] = {"kind": w["kind"], "started_at": w["started_at"], **_totals(w),
                       "ridge": ridge(w["kind"], rows, w["started_at"], w["ended_at"])}
    from . import coach
    out["coach"] = coach.closing_line(db, now)
    week = db.execute("SELECT count(*) n, coalesce(sum(moving_s), 0) s FROM workouts "
                      "WHERE ended_at IS NOT NULL AND started_at > ?", (now - 7 * 86400,)).fetchone()
    out["week"] = {"workouts": week["n"], "moving_s": week["s"]}
    return out
