"""Body weight from a home scale. Files only: the phone app talks to the scale.

One JSON file per weigh-in: {"kind": "weight-v1", "at": <ms since 1970>, "kg": 80.55, "source": "RENPHO ES-CS20M"}.
Body fat and similar numbers from home scales are rough guesses, so they are not kept.
"""
import json
from datetime import datetime

from . import watch

LB = 2.2046226218


def _valid(d):
    return (isinstance(d, dict) and d.get("kind") == "weight-v1" and type(d.get("at")) is int and 1_500_000_000_000 <= d["at"] <= 4_000_000_000_000
            and type(d.get("kg")) in (int, float) and 20 <= d["kg"] <= 300)


def readings(folder=None):
    """(weigh-ins in time order without repeats, how many files were unreadable)."""
    folder, found, bad = folder or watch.FOLDER.parent / "weight", {}, 0
    for path in folder.glob("*.json") if folder.is_dir() else ():
        try:
            d = json.loads(path.read_text())
        except (OSError, ValueError):
            d = None
        if _valid(d):
            found[d["at"], d["kg"]] = d
        else:
            bad += 1
    return [d for _, d in sorted(found.items())], bad


def report(days=90, folder=None):
    """The first weigh-in of each day, so stepping on twice doesn't count twice, and the change over the period."""
    rows, bad = readings(folder)
    since, daily = datetime.now().timestamp() * 1000 - max(1, min(days, 3650)) * 86_400_000, {}
    for d in rows:
        if d["at"] >= since:
            daily.setdefault(datetime.fromtimestamp(d["at"] / 1000).date().isoformat(), d["kg"])
    out = [{"day": day, "kg": round(kg, 2), "lb": round(kg * LB, 1)} for day, kg in daily.items()]
    return {"days": days, "latest": out[-1] if out else None, "change_lb": round(out[-1]["lb"] - out[0]["lb"], 1) if len(out) > 1 else None,
            "unreadable_files": bad, "weigh_ins": out[::-1]}
