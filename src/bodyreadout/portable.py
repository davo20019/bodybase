"""Import completed portable workouts. Includes optional read-only machine frames."""
import hashlib
import json
import time
import uuid
from contextlib import closing

from .config import KINDS
from .sessions import is_moving, summarize
from .store import Store, SAMPLE, SUMMARY, RAW, PULSE_SOURCES
from . import fitshow, renpho
from pulse_insights.workouts import pulse_drop

KIND = "portable-workout-v1"
# Wire order and scales match FitnessData.Sample on Android. No radio identifiers.
COLUMNS = (
    ("speed_kmh", 0, 65535, 100), ("cadence_rpm", 0, 65535, 2),
    ("power_w", -32768, 32767, 1), ("resistance", -32768, 32767, 1),
    ("incline_pct", -32768, 32767, 10), ("heart_rate", 1, 255, 1),
    ("machine_distance_m", 0, 16777215, 1), ("machine_kcal", 0, 65534, 1),
    ("rate_per_min", 0, 131070, 2),
)


def _validate_sources(events, samples):
    """One initial label and ordered transitions, each on a saved sample."""
    if not isinstance(events, list) or not 1 <= len(events) <= len(samples):
        raise ValueError("Invalid workout pulse sources")
    index, current = 0, None
    for sample in samples:
        if index < len(events):
            event = events[index]
            if (not isinstance(event, list) or len(event) != 2 or type(event[0]) is not int
                    or event[0] < sample[0] or event[1] not in PULSE_SOURCES or event[1] == current):
                raise ValueError("Invalid workout pulse source change")
            if event[0] == sample[0]:
                current = event[1]
                index += 1
        if current is None or (current == "none") != (sample[6] is None):
            raise ValueError("Workout pulse source does not match the sample")
    if index != len(events):
        raise ValueError("Unmatched workout pulse source change")


def decode(doc, *, trim=True):
    if (set(doc) - {"heart_rate_sources"} != {"kind", "id", "machine", "samples"} or doc["kind"] != KIND
            or not isinstance(doc["id"], str) or str(uuid.UUID(doc["id"])) != doc["id"]
            or doc["machine"] not in KINDS or not isinstance(doc["samples"], list)
            or not 1 <= len(doc["samples"]) <= 43201):
        raise ValueError("Invalid workout")
    rows = []
    latest = int(time.time() * 1000) + 300000
    previous = 0
    for sample in doc["samples"]:
        if (not isinstance(sample, list) or len(sample) not in (10, 11) or type(sample[0]) is not int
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
        row[RAW] = None
        if len(sample) == 11:
            value = sample[10]
            if (doc["machine"] not in ("bike", "treadmill") or not isinstance(value, str)
                    or not 2 <= len(value) <= 110 or bytes.fromhex(value).hex() != value):
                raise ValueError("Invalid machine frame")
            packet = bytes.fromhex(value)
            if doc["machine"] == "bike":
                row.update(renpho.decode(packet) or {})
            else:
                row["steps"] = fitshow.steps(packet)
        rows.append(row)
    if "heart_rate_sources" in doc:
        _validate_sources(doc["heart_rate_sources"], doc["samples"])
    if not trim:
        return rows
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


def receive(path, doc, weight_kg=None, *, local_journal=False, require_copy=False):
    all_rows = decode(doc, trim=False)
    moving = [i for i, row in enumerate(all_rows) if is_moving(doc["machine"], row)]
    if not moving:
        raise ValueError("Empty workout")
    rows = all_rows[moving[0]:moving[-1]+1]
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
            if require_copy and not db.execute("SELECT 1 FROM workouts WHERE machine=? AND ended_at IS NOT NULL",
                                               ("phone-" + doc["id"],)).fetchone():
                raise ValueError("Previously skipped workout requires reconciliation")
            return
        if local_journal:
            # The validated journal replaces only its own in-progress projection.
            # Rollback retains that projection if the final import cannot commit.
            db.execute("DELETE FROM workouts WHERE ended_at IS NULL AND machine=?", ("journal-" + doc["id"],))
        # A machine can broadcast to both receivers. Keep a matching home session once.
        overlap = db.execute("""SELECT started_at, ended_at, avg_speed_kmh, avg_cadence_rpm, avg_rate_per_min
                            FROM workouts WHERE kind=?
                            AND started_at<=? AND (ended_at IS NULL OR ended_at>=?)""",
                            (kind, end, start)).fetchall()
        if any(w["ended_at"] is None for w in overlap):
            raise ValueError("Wait until home recording finishes")
        db.execute("INSERT INTO portable_imports VALUES (?,?)", (doc["id"], digest))
        if any(_same_recording(w, start, end, summary) for w in overlap):
            if require_copy:
                raise ValueError("Review overlapping workouts before copying")
            return
        result = db.execute(f"""INSERT INTO workouts(machine,kind,started_at,ended_at,{','.join(SUMMARY)})
                          VALUES (?,?,?,?{',?'*len(SUMMARY)})""",
                          ("phone-" + doc["id"], kind, start, end, *(summary[k] for k in SUMMARY)))
        columns = (*SAMPLE, RAW)
        db.executemany(f"INSERT INTO samples(workout_id,t,{','.join(columns)}) VALUES (?,?{',?'*len(columns)})",
                       ((result.lastrowid, r["t"], *(r[k] for k in columns)) for r in rows))
        # Keep the entire source timeline, including any post-movement recovery.
        db.executemany("INSERT INTO workout_pulse_sources(workout_id,timestamp_ms,source) VALUES (?,?,?)",
                       ((result.lastrowid, stamp, source) for stamp, source in doc.get("heart_rate_sources", ())))
        recovery = pulse_drop(((r["t"], r["heart_rate"]) for r in all_rows if end-10 <= r["t"] <= end+125), end)
        if any(recovery[k] is not None for k in ("drop_60s", "drop_120s")):
            db.execute("INSERT INTO recovery(workout_id,end_bpm,bpm_60s,bpm_120s) VALUES (?,?,?,?)",
                       (result.lastrowid, recovery["end_bpm"], recovery["bpm_60s"], recovery["bpm_120s"]))
