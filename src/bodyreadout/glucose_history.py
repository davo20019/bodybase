"""Blood sugar history for the phone: every reading with one plain sentence and what came shortly before it.

Built from what is already stored. Readings are compared only with others taken at the same time around food. No cause, no advice.
"""
import sqlite3
import time
from contextlib import closing
from statistics import median, quantiles

from . import glucose
from .phone_use import sleeps

HOUR, DAY = 3_600_000, 86_400_000
ENOUGH = 8  # readings of one kind before calling a range usual
NAMES = {"fasting": "fasting", "before_meal": "before-meal", "after_meal": "after-meal", "bedtime": "bedtime"}


def usual(values):
    """The middle eight in ten, so one odd day does not stretch it. None until there are enough."""
    if len(values) < ENOUGH:
        return None
    tenths = quantiles(values, n=10, method="inclusive")
    return [round(tenths[0]), round(tenths[-1])]


def trend(rows, now, name="fasting"):
    """The last two weeks against the two before. A home meter is not exact, so a small change is no change."""
    late = [d["mg_dl"] for d in rows if now - 14 * DAY <= d["at"] <= now]
    early = [d["mg_dl"] for d in rows if now - 28 * DAY <= d["at"] < now - 14 * DAY]
    if min(len(late), len(early)) < 4:
        return None
    a, b = median(early), median(late)
    way = "about the same as" if abs(b - a) < .08 * a else "higher than" if b > a else "lower than"
    return f"Lately your {name} readings are {way} two weeks ago: typically {round(b)} now, {round(a)} then."


def sentence(row, ranges, counts):
    value, when = row["mg_dl"], row.get("when")
    # These come first: a number can be usual for someone and still be low or very high.
    if value < 70:
        return "Under 70 mg/dL is considered low."
    if value > 250:
        return "Above 250 mg/dL is considered very high."
    if when is None:
        return "Not compared, because it isn’t marked as before or after food."
    if not (known := ranges.get(when)):
        left = ENOUGH - counts[when]
        return f"{left} more {NAMES[when]} reading{'' if left == 1 else 's'} and you’ll see your usual range."
    low, high = known
    place = "Below" if value < low else "Above" if value > high else "Within"
    return f"{place} your usual {NAMES[when]} range, {low} to {high}."


def _workouts(db_path):
    if not db_path.exists():
        return []
    try:
        with closing(sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)) as db:
            return [(int(a * 1000), int(b * 1000), kind) for a, b, kind in db.execute(
                "SELECT started_at, ended_at, kind FROM workouts WHERE ended_at IS NOT NULL UNION ALL "
                "SELECT started_at, ended_at, 'strength' FROM strength_sessions WHERE ended_at IS NOT NULL")]
    except sqlite3.Error:
        return []


def _before(at, meals, nights, workouts):
    """What was measured or logged shortly before a reading, nearest first of each kind."""
    out = []
    if eaten := [m for m in meals if 0 <= at - m["at"] <= 3 * HOUR]:
        m = max(eaten, key=lambda m: m["at"])
        food = (m["nutrition"] or {}).get("food")
        out.append({"what": "meal", "at": m["at"], "name": food[:120] if isinstance(food, str) else None})
    if done := [w for w in workouts if 0 <= at - w[1] <= 3 * HOUR]:
        a, b, kind = max(done, key=lambda w: w[1])
        out.append({"what": "workout", "at": b, "name": kind, "minutes": round((b - a) / 60_000)})
    if slept := [n for n in nights if 0 <= at - n[1] <= 4 * HOUR]:
        a, b = max(slept, key=lambda n: n[1])
        out.append({"what": "sleep", "at": b, "from": a})
    return out


def history(home, db_path, now=None):
    from pulse_insights.meals import entries
    now = now or time.time_ns() // 1_000_000
    rows = [d for d in glucose.readings(home / "glucose")[0] if now - 90 * DAY <= d["at"] <= now + 120_000]
    if not rows:
        return {"usual": {}, "trend": {}, "readings": []}
    kinds = {k: [d for d in rows if d.get("when") == k] for k in NAMES}
    ranges = {k: r for k, v in kinds.items() if (r := usual([d["mg_dl"] for d in v]))}
    counts = {k: len(v) for k, v in kinds.items()}
    # Only meal names and times are used here. Avoid reading the same glucose files a second time.
    meals = sorted(entries(home), key=lambda row: row["at"])[::-1][:180]
    nights, workouts = list(sleeps(home, db_path).values()), _workouts(db_path)
    return {
        "usual": ranges,
        "trend": {k: t for k, v in kinds.items() if (t := trend(v, now, NAMES[k]))},
        "readings": [{**({"id": d["id"], "revision": d["revision"]} if d.get("kind") == "glucose-v2" else {}),
                      "at": d["at"], "mg_dl": d["mg_dl"], "when": d.get("when"), "says": sentence(d, ranges, counts),
                      "before": _before(d["at"], meals, nights, workouts)} for d in rows]}
