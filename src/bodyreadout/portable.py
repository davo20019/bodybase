"""Import completed portable workouts. Only normalized measurements cross the wire."""
import hashlib
import json
import time
import uuid
from contextlib import closing

from .config import KINDS
from .sessions import is_moving, summarize
from .store import Store, SAMPLE, SUMMARY

KIND = "portable-workout-v1"
# Wire order and scales match FitnessData.Sample on Android. No radio identifiers.
COLUMNS = (
    ("speed_kmh", 0, 65535, 100), ("cadence_rpm", 0, 65535, 2),
    ("power_w", -32768, 32767, 1), ("resistance", -32768, 32767, 1),
    ("incline_pct", -32768, 32767, 10), ("heart_rate", 1, 255, 1),
    ("machine_distance_m", 0, 16777215, 1), ("machine_kcal", 0, 65534, 1),
    ("rate_per_min", 0, 131070, 2),
)


def decode(doc):
    if (set(doc) != {"kind", "id", "machine", "samples"} or doc["kind"] != KIND
            or not isinstance(doc["id"], str) or str(uuid.UUID(doc["id"])) != doc["id"]
            or doc["machine"] not in KINDS or not isinstance(doc["samples"], list)
            or not 1 <= len(doc["samples"]) <= 43201):
        raise ValueError("Invalid workout")
    rows = []
    latest = int(time.time() * 1000) + 300000
    previous = 0
    for sample in doc["samples"]:
        if (not isinstance(sample, list) or len(sample) != 10 or type(sample[0]) is not int
                or not 1500000000000 <= sample[0] <= latest or sample[0] <= previous
                or sample[0] - doc["samples"][0][0] > 43200000):
            raise ValueError("Invalid sample time")
        previous = sample[0]
        row = {"t": previous / 1000, "steps": None}
        for (key, low, high, divisor), value in zip(COLUMNS, sample[1:]):
            if value is not None and (type(value) is not int or not low <= value <= high):
                raise ValueError("Invalid measurement")
            row[key] = None if value is None else value / divisor
        if (doc["machine"] != "bike" and row["cadence_rpm"] is not None
                or doc["machine"] not in ("elliptical", "rower") and row["rate_per_min"] is not None):
            raise ValueError("Wrong measurement type")
        rows.append(row)
    moving = [i for i, row in enumerate(rows) if is_moving(doc["machine"], row)]
    if not moving:
        raise ValueError("Empty workout")
    return rows[moving[0]:moving[-1]+1]


def _same_recording(w, start, end, summary):
    # Similar clocks alone are not sufficient evidence to discard a recording.
    shared = min(end, w["ended_at"]) - max(start, w["started_at"])
    if shared < .9 * max(1, end - start, w["ended_at"] - w["started_at"]):
        return False
    comparable = False
    for key in ("avg_speed_kmh", "avg_cadence_rpm", "avg_rate_per_min"):
        a, b = w[key], summary[key]
        if a is not None and b is not None:
            if abs(a - b) > .05 * max(abs(a), abs(b)):
                return False
            comparable |= a > 0
    return comparable


def receive(path, doc, weight_kg=None):
    rows = decode(doc)
    start, end, kind = rows[0]["t"], rows[-1]["t"], doc["machine"]
    summary = summarize(kind, rows, weight_kg)
    digest = hashlib.sha256(json.dumps(doc, sort_keys=True, separators=(",", ":")).encode()).digest()
    # A lost ACK retries the exact same id. Never expose an unfinished import to the live tracker.
    with closing(Store(path).db) as db, db:
        db.execute("BEGIN IMMEDIATE")
        db.execute("CREATE TABLE IF NOT EXISTS portable_imports (id TEXT PRIMARY KEY, digest BLOB NOT NULL)")
        seen = db.execute("SELECT digest FROM portable_imports WHERE id=?", (doc["id"],)).fetchone()
        if seen:
            if seen[0] != digest:
                raise ValueError("Workout id reused")
            return
        # A machine can broadcast to both receivers. Keep a matching home session once.
        overlap = db.execute("""SELECT started_at, ended_at, avg_speed_kmh, avg_cadence_rpm, avg_rate_per_min
                            FROM workouts WHERE kind=?
                            AND started_at<=? AND (ended_at IS NULL OR ended_at>=?)""",
                            (kind, end, start)).fetchall()
        if any(w["ended_at"] is None for w in overlap):
            raise ValueError("Wait until home recording finishes")
        db.execute("INSERT INTO portable_imports VALUES (?,?)", (doc["id"], digest))
        if any(_same_recording(w, start, end, summary) for w in overlap):
            return
        result = db.execute(f"""INSERT INTO workouts(machine,kind,started_at,ended_at,{','.join(SUMMARY)})
                          VALUES (?,?,?,?{',?'*len(SUMMARY)})""",
                          ("phone-" + doc["id"], kind, start, end, *(summary[k] for k in SUMMARY)))
        db.executemany(f"INSERT INTO samples(workout_id,t,{','.join(SAMPLE)}) VALUES (?,?{',?'*len(SAMPLE)})",
                       ((result.lastrowid, r["t"], *(r[k] for k in SAMPLE)) for r in rows))
