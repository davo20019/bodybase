"""Completed desktop sessions. The recorder's SQLite database is the durable outbox."""

from contextlib import closing
import hashlib
import json
import math
import sqlite3
import time
import uuid

from .config import KINDS
from .store import SAMPLE, SUMMARY, RAW, Store

MAX_PACKET = 32 * 1024 * 1024
RECOVERY_WAIT = 130  # followup.flush may still update a finished session for 127 seconds
COLUMNS = ("t", *SAMPLE, RAW)


def initialize(path):
    with closing(Store(path).db) as db, db:
        db.execute("""CREATE TABLE IF NOT EXISTS deliveries (
            workout INTEGER PRIMARY KEY REFERENCES workouts(id), uid TEXT NOT NULL UNIQUE, receipt TEXT)""")


def encode(db, wid, uid):
    kind, start, end, *summary = db.execute(
        f"SELECT kind,started_at,ended_at,{','.join(SUMMARY)} FROM workouts WHERE id=?", (wid,)
    ).fetchone()
    samples = db.execute(
        f"SELECT {','.join(COLUMNS)} FROM samples WHERE workout_id=? ORDER BY t", (wid,)
    ).fetchall()
    recovery = db.execute(
        "SELECT end_bpm,bpm_60s,bpm_120s FROM recovery WHERE workout_id=?", (wid,)
    ).fetchone()
    return json.dumps(
        dict(
            kind="home-workout-v1",
            id=uid,
            machine=kind,
            start=start,
            end=end,
            summary=summary,
            samples=samples,
            recovery=recovery,
        ),
        separators=(",", ":"),
        allow_nan=False,
    ).encode()


def next_session(path, *, final=False):
    """Select again after a lost ACK. Never remove a session from the recording database."""
    with closing(sqlite3.connect(path)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        if final and db.execute("SELECT 1 FROM workouts WHERE ended_at IS NULL").fetchone():
            raise ValueError("Finish recording first")
        # Enqueue only after the recovery window, including after a process restart.
        cutoff = time.time() - RECOVERY_WAIT
        if final and db.execute("SELECT 1 FROM workouts WHERE ended_at>?", (cutoff,)).fetchone():
            raise ValueError("Wait for pulse recovery")
        row = db.execute(
            """SELECT w.id,d.uid FROM workouts w LEFT JOIN deliveries d ON w.id=d.workout
                            WHERE w.ended_at<=? AND d.receipt IS NULL ORDER BY w.id LIMIT 1""",
            (cutoff,),
        ).fetchone()
        if not row:
            return None
        wid, uid = row
        if uid is None:
            uid = str(uuid.uuid4())
            db.execute("INSERT INTO deliveries(workout,uid) VALUES (?,?)", (wid, uid))
        payload = encode(db, wid, uid)
        if len(payload) > MAX_PACKET:
            raise ValueError("Oversized session requires manual review")
        return payload


def acknowledge(path, uid, digest):
    with closing(sqlite3.connect(path)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        row = db.execute("SELECT workout FROM deliveries WHERE uid=?", (uid,)).fetchone()
        if not row or digest != hashlib.sha256(encode(db, row[0], uid)).hexdigest():
            raise ValueError("Wrong session receipt")
        db.execute("UPDATE deliveries SET receipt=? WHERE uid=?", (digest, uid))


def validate(doc):
    if (
        not isinstance(doc, dict)
        or set(doc) != {"kind", "id", "machine", "start", "end", "summary", "samples", "recovery"}
        or doc["kind"] != "home-workout-v1"
        or doc["machine"] not in KINDS
        or not isinstance(doc["id"], str)
        or str(uuid.UUID(doc["id"])) != doc["id"]
    ):
        raise ValueError("Invalid session")

    def numeric(value):
        return type(value) in (int, float) and math.isfinite(value) and abs(value) < 1e13

    def vector(row, size):
        return isinstance(row, list) and len(row) == size and all(x is None or numeric(x) for x in row)

    start, end = doc["start"], doc["end"]
    if (
        not numeric(start)
        or not numeric(end)
        or not 0 < start <= end <= time.time() + 300
        or not vector(doc["summary"], len(SUMMARY))
        or not isinstance(doc["samples"], list)
        or not doc["samples"]
    ):
        raise ValueError("Invalid session values")
    previous = 0
    for row in doc["samples"]:
        if (
            not isinstance(row, list)
            or not vector(row[:-1], len(COLUMNS) - 1)
            or not numeric(row[0])
            or row[0] <= previous
            or row[0] > time.time() + 300
            or (row[-1] is not None and (not isinstance(row[-1], str) or len(row[-1]) > 4096))
        ):
            raise ValueError("Invalid sample")
        previous = row[0]
    rec = doc["recovery"]
    if rec is not None and (not vector(rec, 3) or rec[0] is None):
        raise ValueError("Invalid recovery")


def receive(path, payload):
    """Commit the original samples, summary, recovery and idempotency key together."""
    if len(payload) > MAX_PACKET:
        raise ValueError("Session too large")
    doc = json.loads(payload)
    validate(doc)
    digest = hashlib.sha256(payload).digest()
    uid = doc["id"]
    with closing(Store(path).db) as db, db:
        db.execute("BEGIN IMMEDIATE")
        db.execute("CREATE TABLE IF NOT EXISTS portable_imports (id TEXT PRIMARY KEY, digest BLOB NOT NULL)")
        seen = db.execute("SELECT digest FROM portable_imports WHERE id=?", (uid,)).fetchone()
        if seen:
            if seen[0] != digest:
                raise ValueError("Changed session")
        else:
            if db.execute(
                """SELECT 1 FROM workouts WHERE kind=? AND started_at<=?
                            AND (ended_at IS NULL OR ended_at>=?)""",
                (doc["machine"], doc["end"], doc["start"]),
            ).fetchone():
                raise ValueError("Overlapping recordings require review")
            cols = ("machine", "kind", "started_at", "ended_at", *SUMMARY)
            wid = db.execute(
                f"INSERT INTO workouts({','.join(cols)}) VALUES ({','.join('?' * len(cols))})",
                ("desktop-" + uid, doc["machine"], doc["start"], doc["end"], *doc["summary"]),
            ).lastrowid
            db.executemany(
                f"INSERT INTO samples(workout_id,{','.join(COLUMNS)}) VALUES (?,{','.join('?' * len(COLUMNS))})",
                ((wid, *row) for row in doc["samples"]),
            )
            if doc["recovery"] is not None:
                db.execute("INSERT INTO recovery VALUES (?,?,?,?)", (wid, *doc["recovery"]))
            db.execute("INSERT INTO portable_imports VALUES (?,?)", (uid, digest))
    return {"id": uid, "digest": digest.hex()}


def verify_delivery(recorder, restored):
    """A return to desktop must include each delivered session and its precise stored contents."""
    if next_session(recorder, final=True) is not None:
        raise ValueError("Undelivered workouts")
    with closing(sqlite3.connect(recorder)) as src, closing(sqlite3.connect(restored)) as dst:
        for wid, uid, digest in src.execute("SELECT workout,uid,receipt FROM deliveries"):
            row = dst.execute("SELECT id FROM workouts WHERE machine=?", ("desktop-" + uid,)).fetchone()
            if (
                not row
                or digest != hashlib.sha256(encode(src, wid, uid)).hexdigest()
                or digest != hashlib.sha256(encode(dst, row[0], uid)).hexdigest()
            ):
                raise ValueError("Unverified recorder history")
