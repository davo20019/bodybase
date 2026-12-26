"""Sleep and recovery data, sent by the Health Connect to Webhook app on an Android phone.

https://github.com/mcnaveen/health-connect-webhook
"""
import os
import secrets
from datetime import datetime

from .config import data_dir

STAGES = {"1": "awake", "2": "asleep", "3": "awake", "4": "light", "5": "deep", "6": "rem", "7": "awake"}
READINGS = {"resting_heart_rate": "bpm", "heart_rate_variability": "rmssd_millis"}  # everything else is ignored
LIMIT = 8_000_000  # bytes in one delivery


def token():
    """The password the phone sends. Made on first use, readable only by you."""
    path = data_dir() / "health-token"
    if not path.exists():
        with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as f:
            f.write(secrets.token_urlsafe(18))
    return path.read_text().strip()


def allowed(sent):
    return secrets.compare_digest((sent or "").encode(), token().encode())


def _when(text):
    t = datetime.fromisoformat(text)
    if t.tzinfo is None:
        raise ValueError("time without a zone")
    return t.timestamp()


def _stage(value):
    text = str(value).lower()
    return STAGES.get(text) or next((s for s in ("awake", "light", "deep", "rem") if s in text),
                                    "awake" if "out_of_bed" in text else "asleep")


def save(db, body):
    """Repeated and edited records replace the earlier copy."""
    nights, readings = [], []
    for s in body.get("sleep") or []:
        end = _when(s["session_end_time"])
        total = dict.fromkeys(("awake", "asleep", "light", "deep", "rem"), 0)
        for part in s.get("stages") or []:
            total[_stage(part["stage"])] += part["duration_seconds"]
        slept = sum(v for k, v in total.items() if k != "awake") or s["duration_seconds"]
        nights.append(((s.get("metadata") or {}).get("id") or f"end-{end:.0f}", end - s["duration_seconds"], end,
                       slept, total["awake"], total["light"], total["deep"], total["rem"]))
    for kind, field in READINGS.items():
        readings += [(kind, _when(r["time"]), r[field]) for r in body.get(kind) or []]
    gone = [(d["id"],) for d in body.get("deleted") or [] if d.get("type") == "sleep"]
    with db:
        db.executemany("INSERT OR REPLACE INTO sleep VALUES (?, ?, ?, ?, ?, ?, ?, ?)", nights)
        db.executemany("INSERT OR REPLACE INTO health VALUES (?, ?, ?)", readings)
        db.executemany("DELETE FROM sleep WHERE id = ?", gone)
    return len(nights), len(readings)


def nights(db, since):
    """One entry per day you woke up, naps included."""
    out = {}
    for s in db.execute("SELECT * FROM sleep WHERE ended_at > ? ORDER BY ended_at", (since,)):
        day = datetime.fromtimestamp(s["ended_at"]).date().isoformat()
        n = out.setdefault(day, {"date": day, "slept_hours": 0, "deep_hours": 0, "rem_hours": 0, "awake_hours": 0})
        for key, column in (("slept", "slept_s"), ("deep", "deep_s"), ("rem", "rem_s"), ("awake", "awake_s")):
            n[f"{key}_hours"] = round(n[f"{key}_hours"] + s[column] / 3600, 2)
    for kind, name in (("resting_heart_rate", "resting_heart_rate"), ("heart_rate_variability", "hrv_ms")):
        values = {}
        for r in db.execute("SELECT * FROM health WHERE kind = ? AND t > ?", (kind, since)):
            values.setdefault(datetime.fromtimestamp(r["t"]).date().isoformat(), []).append(r["value"])
        for day, v in values.items():
            out.setdefault(day, {"date": day})[name] = round(sum(v) / len(v), 1)
    return [out[d] for d in sorted(out)]
