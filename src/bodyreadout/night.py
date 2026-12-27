"""One line per night: pulse jumps, snoring, wake-ups, oxygen drops and how you felt, so nights can be compared.

Reads what the watch and phone apps saved. It describes signals; it does not detect or score sleep apnea.
"""
import csv
import json
from bisect import bisect_left
from datetime import datetime, timedelta
from statistics import median

from . import ring, watch
from .config import data_dir

VERSION = 2
JUMP = 12  # beats per minute above the minute before
SNORE = 5000  # the phone's sound score, out of 10000
NOTES = ["night_of", "cpap", "rested_1_to_5", "remembered_wakeups", "pain_0_to_10", "note"]


def _documents(folder, pattern):
    for path in sorted(folder.glob(pattern)):
        try:
            yield json.loads(path.read_text())
        except (OSError, ValueError):
            continue


def _sounds(home, start, end):
    frames = {}
    for doc in _documents(home / "sound", "*/*.json"):
        for t, *scores in doc.get("frames", ()):
            if start <= t / 1000 < end and scores:
                frames[t / 1000] = scores[0]
    return sorted(frames.items())


def _stages(home, start, end):
    found = {}
    for doc in _documents(home / "health", "*-stage.json"):
        for a, name, b in doc.get("records", ()):
            if start <= a / 1000 < end:
                found[a / 1000] = (b / 1000, str(name).lower())
    return [(a, b, name) for a, (b, name) in sorted(found.items())]


def _oxygen(home, start, end):
    found = {}
    for doc in _documents(home / "oxygen", "*.json"):
        if not doc.get("kind", "").startswith("watch-spot"):  # those are taken while awake
            for t, percent, *_ in doc.get("records", ()):
                if start <= t / 1000 < end:
                    found[t / 1000] = percent
    return sorted(found.items())


def jumps(pulse):
    """Moments when the pulse rose suddenly and stayed up for 10 seconds. At most one a minute."""
    times, out = [t for t, _ in pulse], []
    if not pulse:
        return out
    k = times[0] + 60
    while k < times[-1]:
        i, j, n = bisect_left(times, k - 60), bisect_left(times, k), bisect_left(times, k + 10)
        if j - i > 30 and n - j > 5 and median(v for _, v in pulse[j:n]) - median(v for _, v in pulse[i:j]) >= JUMP:
            out.append(k)
            k += 60
        k += 5
    return out


def drops(oxygen, below=90, apart=180):
    """Runs of readings under the limit. Length is from first to last low reading, so one alone counts as 0."""
    runs = []
    for t, percent in oxygen:
        if percent >= below:
            runs.append(None)
        elif runs and runs[-1] and t - runs[-1][1] <= apart:
            runs[-1] = [runs[-1][0], t, min(runs[-1][2], percent)]
        else:
            runs.append([t, t, percent])
    return [r for r in runs if r]


def _ring(home, start, end):
    """What the finger ring measured during the night. Kept apart from the watch: the two are not interchangeable."""
    found, bad = ring.recordings(home / "ring")
    seconds = {}
    for r in found:
        for i, row in enumerate(r["rows"]):
            if start <= r["start"] + i < end:
                seconds[r["start"] + i] = row
    oxygen = [(t, o) for t, (o, _) in sorted(seconds.items()) if o is not None]
    out = {"problems": bad} if bad else {}
    if len(oxygen) < 600:
        return out | ({"note": "less than 10 minutes of usable oxygen"} if seconds else {})
    low = drops(oxygen, apart=5)
    return out | {"usable_hours": round(len(oxygen) / 3600, 1), "unusable_minutes": round((len(seconds) - len(oxygen)) / 60),
                  "average": round(sum(o for _, o in oxygen) / len(oxygen), 1), "lowest": min(o for _, o in oxygen),
                  "minutes_below_90": round(sum(o < 90 for _, o in oxygen) / 60, 1),
                  "drops_below_90": [{"at": _clock(s), "seconds": round(e - s) + 1, "lowest": v} for s, e, v in low],
                  "ring_summaries": [r["ring_summary"] for r in found if r["start"] < end and r["start"] + len(r["rows"]) > start]}


def _clock(t):
    return datetime.fromtimestamp(t).strftime("%I:%M %p").lstrip("0")


def _analyze(session, base):
    folder, home = watch._folder(session, base), base.parent
    problems, pulse, off, start, last = {"missing_parts": 0, "damaged_parts": 0}, [], [], None, 0
    for meta, t, sensor, accuracy, values in watch._readings(folder, problems):
        start = meta["epoch_ms"] / 1000
        last = max(last, t)
        kind = meta["sensors"][sensor]["id"] if sensor >= 0 else None
        if kind == watch.HEART and accuracy > 0 and values[0] > 0:
            pulse.append((start + t, values[0]))
        elif kind == watch.OFF_BODY:
            off.append((start + t, values[0] == 0))
    end = start + last
    stages, oxygen = _stages(home, start, end), _oxygen(home, start, end)
    a, b = (stages[0][0], stages[-1][1]) if stages else (start, end)
    pulse = [p for p in sorted(pulse) if a <= p[0] < b]
    sounds = _sounds(home, a, b)
    snores = [t for t, score in sounds if score >= SNORE]
    ups = jumps(pulse)
    after = sum(1 for k in ups if bisect_left(snores, k + 10) > bisect_left(snores, k - 120))
    away, since = 0, None
    for t, gone in sorted(off) + [(end, False)]:
        if gone and since is None:
            since = t
        elif not gone and since is not None:
            away, since = away + t - since, None
    out = {"id": session, "night_of": (datetime.fromtimestamp(start) - timedelta(hours=12)).date().isoformat(),
           "from": _clock(a), "to": _clock(b), "window": "sleep, from Samsung" if stages else "whole recording",
           "pulse_median": median(v for _, v in pulse) if pulse else None, "pulse_min": min((v for _, v in pulse), default=None),
           "pulse_jumps": len(ups), "pulse_jumps_after_snoring": after if sounds else None, "pulse_jump_times": [_clock(t) for t in ups],
           "snoring_minutes": round(len(snores) * .975 / 60, 1) if sounds else None,
           "listened_minutes": round(len(sounds) * .975 / 60) if sounds else None,
           "off_wrist_minutes": round(away / 60, 1), **problems}
    if stages:
        out["asleep_minutes"] = round(sum(e - s for s, e, n in stages if n != "awake") / 60)
        out["wakeups"] = sum(n == "awake" for *_, n in stages)
    low = drops(oxygen)
    if len(oxygen) >= 30:
        out |= {"oxygen_lowest": min(v for _, v in oxygen), "oxygen_drops_below_90": len(low),
                "oxygen_drops": [{"at": _clock(s), "seconds": round(e - s), "lowest": v} for s, e, v in low]}
    else:
        out["oxygen_note"] = f"{len(oxygen)} oxygen readings: too few to look for drops"
    if found := _ring(home, a, b):
        out["ring"] = found
    return out


def notes():
    try:
        with open(data_dir() / "morning-notes.csv", newline="") as f:
            return {r["night_of"]: {k: v for k, v in r.items() if k != "night_of" and v} for r in csv.DictReader(f)}
    except FileNotFoundError:
        return {}


def report(session, base=None):
    base = base or watch.FOLDER
    folder = watch._folder(session, base)
    files = [p for f in (folder, base.parent / "health", base.parent / "oxygen", base.parent / "ring") if f.is_dir() for p in f.iterdir()]
    files += (base.parent / "sound").glob("*")
    state = [VERSION, sorted((p.name, p.stat().st_size, int(p.stat().st_mtime)) for p in files)]
    cache = data_dir() / "watch-summaries" / f"{session}-night.json"
    try:
        saved = json.loads(cache.read_text())
        if saved["state"] == json.loads(json.dumps(state)):
            return saved["night"]
    except (OSError, ValueError, KeyError):
        pass
    result = _analyze(session, base)
    cache.parent.mkdir(mode=0o700, exist_ok=True)
    cache.write_text(json.dumps({"state": state, "night": result}))
    return result


def nights(limit=14, base=None):
    """Newest first. Recordings under an hour are tests, not nights."""
    out, said = [], notes()
    for r in watch.recordings(base):
        if len(out) == limit:
            break
        if r["mode"] == "night" and watch.summary(r["id"], base)["minutes"] >= 60:
            night = report(r["id"], base)
            out.append(night | {"morning_notes": said.get(night["night_of"], {})})
    return out


def text(rows):
    lines = []
    for n in rows:
        said = n["morning_notes"]
        lines.append(f"Night of {n['night_of']}, {n['from']} to {n['to']}, CPAP: {said.get('cpap', 'not noted')}")
        pairs = [("asleep", n.get("asleep_minutes"), " min"), ("brief wake-ups", n.get("wakeups"), ""), ("pulse", n["pulse_median"], ""),
                 ("pulse jumps", n["pulse_jumps"], f" ({n['pulse_jumps_after_snoring']} soon after snoring)" if n["pulse_jumps_after_snoring"] is not None else ""),
                 ("possible snoring", n["snoring_minutes"], " min"), ("oxygen drops below 90%", n.get("oxygen_drops_below_90"), ""),
                 ("lowest oxygen", n.get("oxygen_lowest"), "%"), ("ring: lowest oxygen", n.get("ring", {}).get("lowest"), "%"), ("ring: minutes below 90%", n.get("ring", {}).get("minutes_below_90"), ""),
                 ("rested", said.get("rested_1_to_5"), " of 5"),
                 ("pain", said.get("pain_0_to_10"), " of 10"), ("watch off wrist", n["off_wrist_minutes"] or None, " min")]
        lines += [f"  {name}: {value if value is not None else 'no data'}{extra if value is not None else ''}" for name, value, extra in pairs
                  if value is not None or not name.startswith(("watch off", "ring"))]
        lines.append("")
    return "\n".join(lines) or "No nights recorded yet."
