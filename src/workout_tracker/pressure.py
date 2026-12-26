"""Blood pressure readings from a home cuff. Files only: the phone app talks to the cuff.

One JSON file per reading: {"kind": "pressure-v1", "at": <ms since 1970>, "systolic": 118, "diastolic": 76,
"pulse": 64 or null, "irregular": true, false or null, "source": "A&D UA-651BLE"}. Pressures are in mmHg.
"""
import json
from datetime import datetime

from . import watch

SITTING = 600  # readings this close together count as one sitting


def _valid(d):
    def whole(v, low, high):
        return type(v) is int and low <= v <= high
    return (isinstance(d, dict) and d.get("kind") == "pressure-v1" and whole(d.get("at"), 1_500_000_000_000, 4_000_000_000_000)
            and whole(d.get("systolic"), 50, 300) and whole(d.get("diastolic"), 20, 200) and d["systolic"] > d["diastolic"]
            and (d.get("pulse") is None or whole(d["pulse"], 25, 250)) and d.get("irregular") in (True, False, None))


def readings(folder=None):
    """(readings in time order without repeats, how many files were unreadable)."""
    folder, found, bad = folder or watch.FOLDER.parent / "pressure", {}, 0
    for path in folder.glob("*.json") if folder.is_dir() else ():
        try:
            d = json.loads(path.read_text())
        except (OSError, ValueError):
            d = None
        if _valid(d):
            found[d["at"], d["systolic"], d["diastolic"]] = d
        else:
            bad += 1
    return [d for _, d in sorted(found.items())], bad


def sittings(rows):
    """Readings taken together, averaged, so three in a row don't count as three separate times."""
    groups = []
    for d in rows:
        if groups and d["at"] - groups[-1][-1]["at"] <= SITTING * 1000:
            groups[-1].append(d)
        else:
            groups.append([d])
    out = []
    for g in groups:
        start, pulses = datetime.fromtimestamp(g[0]["at"] / 1000).astimezone(), [d["pulse"] for d in g if d.get("pulse")]
        out.append({"at": start.isoformat(timespec="minutes"), "part_of_day": "morning" if 4 <= start.hour < 12 else "evening" if start.hour >= 17 else "other",
                    "systolic": round(sum(d["systolic"] for d in g) / len(g)), "diastolic": round(sum(d["diastolic"] for d in g) / len(g)),
                    "pulse": round(sum(pulses) / len(pulses)) if pulses else None, "readings": len(g),
                    "highest": f"{max(d['systolic'] for d in g)}/{max(d['diastolic'] for d in g)}",
                    "irregular_flagged": any(d.get("irregular") for d in g)})
    return out


def report(days=30, folder=None):
    rows, bad = readings(folder)
    since = datetime.now().timestamp() * 1000 - max(1, min(days, 730)) * 86_400_000
    taken = sittings([d for d in rows if d["at"] >= since])

    def average(items):
        return {"systolic": round(sum(s["systolic"] for s in items) / len(items)), "diastolic": round(sum(s["diastolic"] for s in items) / len(items)),
                "sittings": len(items)} if items else None
    return {"days": days, "average": average(taken), "morning": average([s for s in taken if s["part_of_day"] == "morning"]),
            "evening": average([s for s in taken if s["part_of_day"] == "evening"]), "unreadable_files": bad, "sittings": taken[::-1]}
