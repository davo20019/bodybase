"""Finger-prick blood sugar readings. Files only: the phone app talks to the meter.

One JSON file per reading: {"kind": "glucose-v1", "at": <ms since 1970>, "mg_dl": 104, "when": "fasting", "source": "Accu-Chek Guide"}.
"when" is fasting, before_meal, after_meal, bedtime, or null if nobody said. It is never guessed from the time of day.
"""
import json
import uuid
from datetime import datetime

from . import watch

WHEN = ("fasting", "before_meal", "after_meal", "bedtime")


def _valid(d):
    return (isinstance(d, dict) and d.get("kind") == "glucose-v1" and type(d.get("at")) is int and 1_500_000_000_000 <= d["at"] <= 4_000_000_000_000
            and type(d.get("mg_dl")) is int and 10 <= d["mg_dl"] <= 600 and (d.get("when") is None or d["when"] in WHEN))


def readings(folder=None):
    """(readings in time order without repeats, how many files were unreadable)."""
    folder, found, bad = folder or watch.FOLDER.parent / "glucose", {}, 0
    for path in sorted(folder.glob("*.json")) if folder.is_dir() else ():
        try:
            d = json.loads(path.read_text())
        except (OSError, ValueError):
            d = None
        if isinstance(d, dict) and d.get("kind") == "glucose-v2":
            try:
                identifier = str(uuid.UUID(str(d.get("id"))))
                if (path.name != f"entry-{identifier}.json" or d["id"] != identifier
                        or type(d.get("revision")) is not int or not 0 <= d["revision"] < 2**31
                        or d.get("source") != "manual" or not _valid(dict(d, kind="glucose-v1"))):
                    raise ValueError
                found[d["at"], d["mg_dl"], identifier] = d
            except ValueError:
                bad += 1
        elif not _valid(d):
            bad += 1
        elif (key := (d["at"], d["mg_dl"])) not in found or d.get("when"):  # a repeat that says when it was taken wins
            found[key] = d
    return [d for _, d in sorted(found.items())], bad


def report(days=30, folder=None):
    rows, bad = readings(folder)
    since = datetime.now().timestamp() * 1000 - max(1, min(days, 730)) * 86_400_000
    rows = [d for d in rows if d["at"] >= since]

    def average(when):
        values = [d["mg_dl"] for d in rows if d.get("when") == when]
        return {"average": round(sum(values) / len(values)), "lowest": min(values), "highest": max(values), "readings": len(values)} if values else None
    return {"days": days, "unit": "mg/dL", **{w: average(w) for w in WHEN}, "not_labelled": average(None), "unreadable_files": bad,
            "readings": [{"at": datetime.fromtimestamp(d["at"] / 1000).astimezone().isoformat(timespec="minutes"), "mg_dl": d["mg_dl"], "when": d.get("when")}
                         for d in rows[::-1]]}
