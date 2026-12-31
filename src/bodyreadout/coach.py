"""A line of advice on the workout screen. There is no AI here: an assistant you connect over MCP writes it.

One rule is the tracker's own and needs no assistant or internet: ease off when the heart works harder for the same effort.
"""
import json
import os
import re
import time
from contextlib import closing
from datetime import datetime

from . import live
from .config import data_dir
from .sessions import END_AFTER, MIN_MOVING, is_moving

LONGEST = 90   # characters: more can't be read from a bike
SHOWN = 60     # seconds on the screen
BETWEEN = 20   # seconds before the next one may replace it
CLIMB = 15     # beats per minute above the minutes before
EASE_OFF = "Your heart is working harder. Ease off a little."
RULES = ("Say one short, plain, friendly thing, or nothing. Suggest keeping steady, easing off, cooling down or stopping. "
         "Never suggest going harder, faster or longer than planned: that is switched off. If the person reports chest pain, "
         "faintness or trouble breathing, tell them to stop and get medical help.")


BEAT = 150     # seconds between the moments an assistant is asked to look
CLOSING = 180  # seconds after the last movement in which a closing message is still welcome
# A crude net, not a guarantee: it catches plain wording, and an assistant can still find other words.
PUSHY = re.compile(r"\b(harder|faster|speed up|sprint|push (it|yourself|through|on|more)|go for it|all[- ]out|step it up|more (power|speed|effort|resistance)|"
                   r"(increase|raise|pick up|up) (the|your) (pace|speed|power|resistance|effort|cadence|incline))\b", re.I)


def _file():
    return data_dir() / "coach.json"


def _db():
    path = data_dir() / "workouts.db"
    return closing(live.connect(path)) if path.exists() else None


def _newest(db, now):
    """The latest real workout, running or not, as {"id", "started", "moved", "ended"}. "moved" is the last movement. "ended" is None while it runs."""
    if w := live.current(db, now):
        if w["summary"]["moving_s"] >= MIN_MOVING:
            return {"id": f"{w['id']}-{int(w['started_at'])}", "started": w["started_at"], "moved": min(w["last_moving"], now), "ended": None}
    for w in db.execute("SELECT id, kind, started_at, ended_at FROM workouts ORDER BY started_at DESC LIMIT 5").fetchall():
        end = w["ended_at"]
        if end is None:  # it stopped a moment ago and isn't saved yet, or it only just began
            rows = db.execute("SELECT * FROM samples WHERE workout_id = ? ORDER BY t", (w["id"],)).fetchall()
            moved = [r["t"] for r in rows if is_moving(w["kind"], r)]
            if len(moved) < MIN_MOVING or now - moved[-1] <= END_AFTER[w["kind"]]:
                continue
            end = moved[-1]
        return {"id": f"{w['id']}-{int(w['started_at'])}", "started": w["started_at"], "moved": end, "ended": end}
    return None


def _beat(w):
    """(number, when it began). Counted up to the last movement, so a pause brings no new beat. The end is one more."""
    n = int(max(0, w["moved"] - w["started"]) // BEAT) + 1
    return (n + 1, w["ended"]) if w["ended"] else (n, w["started"] + (n - 1) * BEAT)


def _paused(w, now):
    """The same moment at which the screen starts to say "Paused"."""
    return w["ended"] is None and now - w["moved"] > live.STALE


def _iso(t):
    return datetime.fromtimestamp(t).astimezone().isoformat(timespec="seconds")


def signal(now=None):
    """Whether a workout is running, for assistants that want to be told. No health values. Stays after the end."""
    now = now or time.time()
    db = _db()
    if not db:
        return {"active": False}
    with db as d:
        w = _newest(d, now)
    if not w:
        return {"active": False}
    n, at = _beat(w)
    return {"active": w["ended"] is None, "id": w["id"], "started": _iso(w["started"]), "beat": n, "at": _iso(at)}


def _saved(workout):
    try:
        d = json.loads(_file().read_text())
        return d if d["workout"] == workout and isinstance(d["text"], str) else None
    except (OSError, ValueError, KeyError, TypeError):
        return None


def say(workout_id, beat, text, now=None):
    now = now or time.time()
    text = " ".join("".join(c if c.isprintable() else " " for c in text).split())
    if not text or len(text) > LONGEST:
        raise ValueError(f"Not shown: use 1 to {LONGEST} characters.")
    if PUSHY.search(text):
        raise ValueError("Not shown: suggestions to go harder are switched off.")
    db, w = _db(), None
    if db:
        with db as d:
            w = _newest(d, now)
    if not w or w["id"] != workout_id:
        raise ValueError("Not shown: that workout isn't the current one.")
    n, _ = _beat(w)
    if w["ended"]:
        if beat != n or now - w["ended"] > CLOSING:
            raise ValueError("Not shown: the workout has ended." if beat != n else "Not shown: too long after the end.")
    elif _paused(w, now):
        raise ValueError("Not shown: the workout is paused. Wait for the next beat or the end.")
    elif not 1 <= beat <= n or w["moved"] - (w["started"] + (beat - 1) * BEAT) > BEAT:
        raise ValueError(f"Not shown: too late, the workout is at beat {n} now. Read live_workout again.")
    last = _saved(w["id"])
    if last and 0 <= now - last["at"] < BETWEEN:
        raise ValueError(f"Not shown: wait {BETWEEN} seconds between messages.")
    part = _file().with_suffix(".part")
    part.write_text(json.dumps({"workout": w["id"], "at": now, "text": text}))
    os.replace(part, _file())
    return text


def straining(kind, rows, now):
    """True if the last minute's heart rate is well above the five minutes before it, without more effort to explain it."""
    effort = live.EFFORT[kind]
    moving = [r for r in rows if r["heart_rate"] and r[effort] is not None and is_moving(kind, r)]
    recent = [r for r in moving if now - 60 <= r["t"] <= now]
    before = [r for r in moving if now - 360 <= r["t"] < now - 60]
    if len(recent) < 30 or len(before) < 120:
        return False

    def mean(some, column):
        return sum(r[column] for r in some) / len(some)
    harder = mean(recent, effort) > mean(before, effort) * 1.1
    if kind == "treadmill":
        harder = harder or mean([{"i": r["incline_pct"] or 0} for r in recent], "i") > mean([{"i": r["incline_pct"] or 0} for r in before], "i") + 1
    return not harder and mean(recent, "heart_rate") - mean(before, "heart_rate") >= CLIMB


def _fresh(workout, now):
    d = _saved(workout)
    return d["text"] if d and 0 <= now - d["at"] < SHOWN else None


def line(w, now):
    """What the screen says during a workout. The tracker's own warning comes before anything an assistant wrote."""
    return EASE_OFF if straining(w["kind"], w["rows"], now) else _fresh(f"{w['id']}-{int(w['started_at'])}", now)


def closing_line(db, now):
    w = _newest(db, now)
    return _fresh(w["id"], now) if w else None


def briefing(now=None):
    """What an assistant needs to say something useful about the workout in progress, or the one that just ended."""
    now = now or time.time()
    out, db = signal(now), _db()
    if "id" not in out:
        return out
    with db as d:
        w, history = live.current(d, now), live.history(d)
    out |= {"harder_suggestions_allowed": False, "rules": RULES}
    if not out["active"] or not w:
        ended = datetime.fromisoformat(out["at"]).timestamp()
        return out | {"closing_message_welcome": now - ended <= CLOSING, "last_ones": _past(history[:6])}
    minutes = {}
    for r in w["rows"]:
        minutes.setdefault(int((r["t"] - w["started_at"]) // 60), []).append(r)

    def mean(rows, column):
        values = [r[column] for r in rows if r[column] is not None]
        return round(sum(values) / len(values), 1) if values else None
    columns = ("heart_rate", "power_w", "cadence_rpm", "speed_kmh", "incline_pct")
    if w["kind"] in ("rower", "elliptical"):
        columns += ("rate_per_min",)
    past = [p for p in history if p["kind"] == w["kind"]]
    return out | {"kind": w["kind"], "paused": now - w["last_moving"] > live.STALE, "minutes": round(w["summary"]["moving_s"] / 60, 1),
                  "miles": round(w["summary"]["distance_m"] / 1609.344, 2) if w["summary"]["distance_m"] is not None else None, "on_the_screen_now": line(w, now),
                  "now": dict(live.latest_metrics(w["rows"], now), timestamp_ms=round(w["rows"][-1]["t"] * 1000)),
                  "recent_minutes": [{"minute": m, **{c: v for c in columns if (v := mean(rows, c)) is not None}} for m, rows in sorted(minutes.items())[-10:]],
                  "longest_before_minutes": round(max((p["moving_s"] for p in past), default=0) / 60, 1), "last_ones": _past(past[:5])}


def _past(some):
    return [{"kind": p["kind"], "started": _iso(p["started_at"]), "minutes": round(p["moving_s"] / 60, 1),
             **{k: round(p[k]) for k in ("avg_power_w", "avg_heart_rate") if p.get(k)}} for p in some]
