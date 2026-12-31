"""One line per night: pulse jumps, snoring, wake-ups, oxygen drops and how you felt, so nights can be compared.

Reads what the watch and phone apps saved. It describes signals; it does not detect or score sleep apnea.
"""
import csv
import json
from bisect import bisect_left
from datetime import datetime, timedelta
from statistics import median

from pulse_insights.oxygen_summary import series_rows, summarize

from . import ring, watch
from .config import data_dir

VERSION = 4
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
    found, blocks = {}, []
    for doc in _documents(home / "health", "*-stage.json"):
        for a, name, b in doc.get("records", ()):
            blocks.append((a, b))
            if a / 1000 < end and b / 1000 > start:
                found[max(start, a / 1000)] = (min(end, b / 1000), str(name).lower())
    return [(a, b, name) for a, (b, name) in sorted(found.items())], blocks


def _oxygen(home, start, end, blocks):
    found = {}
    for doc in _documents(home / "oxygen", "*.json"):
        if not doc.get("kind", "").startswith("watch-spot"):  # those are taken while awake
            for t, percent, *_ in doc.get("records", ()):
                found[t] = percent
    summary, samples = summarize(round(start*1000), round(end*1000), blocks, found, series_rows(home))
    return summary, [(t/1000, v) for t,v in samples]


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


def _ring(home, start, end, *, paths=None):
    """Summarize whole files. A watch or sleep window never clips the ring clock."""
    found, bad = ring.recordings(home / "ring", paths)
    selected = [r for r in found if r["start"] < end and r["start"] + len(r["rows"]) > start]
    out = {"problems": bad} if bad else {}
    if not selected:
        return out
    # One value per second if two files overlap. Prefer a usable reading, then
    # the later session. Keep separate file summaries for auditing the choice.
    seconds = {}
    for record in sorted(selected, key=lambda r: r["start"]):
        for i, (oxygen, _) in enumerate(record["rows"]):
            t = record["start"] + i
            if oxygen is not None or t not in seconds:
                seconds[t] = (record["id"], i, oxygen)
    usable = total = low_seconds = count = 0
    lowest = previous = current = None
    events = []
    for t, (key, offset, value) in sorted(seconds.items()):
        if value is None:
            continue
        usable += 1
        total += value
        lowest = value if lowest is None else min(lowest, value)
        if value >= 90:
            continue
        low_seconds += 1
        if previous != (key, offset-1):
            count += 1
            current = dict(recording_id=key, start_second=offset, seconds=0, lowest=value)
            if count <= 200:
                current["at"] = ring.local(t)
                events.append(current)
        current["seconds"] += 1
        if not current["seconds"] or value < current["lowest"]:
            current["lowest_at"] = ring.local(t)
        current["lowest"] = min(current["lowest"], value)
        previous = (key, offset)
    for event in events:
        start_at = datetime.fromisoformat(event["at"]).timestamp()
        event["end_exclusive"] = ring.local(start_at + event["seconds"])
    out.update(scope="Strict filter. Full O2Ring recordings by local start night, independent of watch coverage",
               recordings=[ring.describe(r) for r in selected], ring_summaries=[r["ring_summary"] for r in selected],
               usable_seconds=usable, usable_hours=round(usable/3600, 1),
               unusable_minutes=round((len(seconds)-usable)/60), average=round(total/usable, 1) if usable else None,
               lowest=lowest, seconds_below_90=low_seconds if usable else None,
               minutes_below_90=round(low_seconds/60, 1) if usable else None,
               drop_count_below_90=count if usable else None, drops_below_90=events, drops_truncated=count > len(events))
    if usable < 600:
        out["note"] = "Less than 10 minutes of usable oxygen."
    return out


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
    problems["interrupted"] = meta.get("interrupted") is True
    end = start + last
    stages, blocks = _stages(home, start, end)
    summary, oxygen = _oxygen(home, start, end, blocks)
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
    out = {"id": session, "night_of": ring.night_of(start),
           "from": _clock(a), "to": _clock(b), "window": "sleep, from Samsung" if stages else "whole recording",
           "pulse_median": median(v for _, v in pulse) if pulse else None, "pulse_min": min((v for _, v in pulse), default=None),
           "pulse_jumps": len(ups), "pulse_jumps_after_snoring": after if sounds else None, "pulse_jump_times": [_clock(t) for t in ups],
           "snoring_minutes": round(len(snores) * .975 / 60, 1) if sounds else None,
           "listened_minutes": round(len(sounds) * .975 / 60) if sounds else None,
           "off_wrist_minutes": round(away / 60, 1), **problems}
    if stages:
        out["asleep_minutes"] = round(sum(e - s for s, e, n in stages if n != "awake") / 60)
        out["wakeups"] = sum(n == "awake" for *_, n in stages)
    out["oxygen_summary"] = summary
    notes = []
    if summary["intervals"]["count"]:
        notes.append("Samsung interval averages can hide brief dips. Only whole intervals contribute to the weighted average and reported lows and highs.")
    if summary["individual"]["possible_summary_count"]:
        notes.append("Isolated sleep-start values were set aside as possible summaries.")
    if len(oxygen) >= 30:
        low = drops(oxygen)
        out |= {"oxygen_lowest": min(v for _, v in oxygen), "oxygen_drops_below_90": len(low),
                "oxygen_drops": [{"at": _clock(s), "seconds": round(e - s), "lowest": v} for s, e, v in low]}
    else:
        notes.append(f"Counting runs below 90% requires 30 individual readings. This window has {len(oxygen)}.")
    if notes:
        out["oxygen_note"] = " ".join(notes)
    return out


def notes():
    try:
        with open(data_dir() / "morning-notes.csv", newline="") as f:
            return {r["night_of"]: {k: v for k, v in r.items() if k != "night_of" and v} for r in csv.DictReader(f)}
    except FileNotFoundError:
        return {}


def _watch_report(session, base=None):
    base = base or watch.FOLDER
    folder = watch._folder(session, base)
    files = [p for f in (folder, base.parent / "health", base.parent / "oxygen") if f.is_dir() for p in f.iterdir()]
    files += (base.parent / "sound").glob("*")
    state = [VERSION, sorted((p.name, p.stat().st_size, p.stat().st_mtime_ns) for p in files)]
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


def _ring_days(home, limit, only=None):
    # Read one night at a time. Do not retain an entire archive of one-second rows
    # in the phone process or reparse it for each watch session.
    days, problems = {}, []
    for path in ring.files(home / "ring"):
        try:
            day = ring.night_of(datetime.strptime(path.stem, "%Y%m%d%H%M%S").timestamp())
        except (ValueError, OverflowError, OSError):
            problems.append("Invalid recording name")
            continue
        if only is None or only == day:
            days.setdefault(day, []).append(path)
    results = {}
    for day, paths in days.items():
        noon = datetime.fromisoformat(day) + timedelta(hours=12)
        result = _ring(home, noon.timestamp(), (noon+timedelta(days=1)).timestamp(), paths=paths)
        problems.extend(result.pop("problems", []))
        if result:
            results[day] = result
            if len(results) == limit:
                break
    if problems and results:
        next(iter(results.values()))["problems"] = problems
    return results


def report(session, base=None):
    base = base or watch.FOLDER
    row = _watch_report(session, base)
    day = row["night_of"]
    result = _ring_days(base.parent, 1, only=day).get(day)
    return row | {"ring": result} if result else row


def nights(limit=14, base=None):
    """Watch nights of at least one hour plus complete ring recordings of any length."""
    base = base or watch.FOLDER
    out, said = [], notes()
    rings = _ring_days(base.parent, limit)
    for r in watch.recordings(base):
        if len(out) == limit:
            break
        if r["mode"] == "night" and watch.summary(r["id"], base)["minutes"] >= 60:
            row = _watch_report(r["id"], base)
            day = row["night_of"]
            # Attach the full ring total only once when a watch restarted that night.
            if day in rings:
                row = row | {"ring": rings.pop(day)}
            out.append(row | {"morning_notes": said.get(day, {})})
    for day, summary in rings.items():
        out.append(dict(id=None, night_of=day, window="O2Ring only", ring=summary, morning_notes=said.get(day, {})))
    return sorted(out, key=lambda r: r["night_of"], reverse=True)[:limit]


def text(rows):
    lines = []
    from .ring_review import summary as ring_summary
    for n in rows:
        if n["id"] is None:
            r = n["ring"]
            low = r["seconds_below_90"]
            lines.append(f"Night of {n['night_of']}, O2Ring only, " +
                         (f"{low} seconds below 90%" if low is not None else "no usable oxygen readings"))
            lines.extend(ring_summary(item) for item in r["recordings"])
            continue
        said = n["morning_notes"]
        lines.append(f"Night of {n['night_of']}, {n['from']} to {n['to']}, CPAP: {said.get('cpap', 'not noted')}")
        pairs = [("asleep", n.get("asleep_minutes"), " min"), ("brief wake-ups", n.get("wakeups"), ""), ("pulse", n["pulse_median"], ""),
                 ("pulse jumps", n["pulse_jumps"], f" ({n['pulse_jumps_after_snoring']} soon after snoring)" if n["pulse_jumps_after_snoring"] is not None else ""),
                 ("possible snoring", n["snoring_minutes"], " min"), ("individual runs below 90%", n.get("oxygen_drops_below_90"), ""),
                 ("ring: lowest oxygen", n.get("ring", {}).get("lowest"), "%"), ("ring: minutes below 90%", n.get("ring", {}).get("minutes_below_90"), ""),
                 ("rested", said.get("rested_1_to_5"), " of 5"),
                 ("pain", said.get("pain_0_to_10"), " of 10"), ("watch off wrist", n["off_wrist_minutes"] or None, " min")]
        lines += [f"  {name}: {value if value is not None else 'no data'}{extra if value is not None else ''}" for name, value, extra in pairs
                  if value is not None or not name.startswith(("watch off", "ring", "individual"))]
        lines.extend(ring_summary(item) for item in n.get("ring", {}).get("recordings", []))
        summary = n["oxygen_summary"]
        for key, label in (("intervals", "Samsung intervals"), ("individual", "Individual readings")):
            row = summary[key]
            if row["count"]:
                stats = [f"{name} {row[name+'_pct']}%" for name in ("average", "minimum", "maximum")
                         if row[name+"_pct"] is not None]
                lines.append(f"  {label} ({row['count']}) " + ", ".join(stats))
        intervals = summary["intervals"]
        if intervals["count"]:
            lines.append(f"  Interval coverage {intervals['covered_min']} of {summary['window_min']} min "
                         f"({intervals['coverage_pct']}%), {intervals['gap_min']} min uncovered")
        if n.get("oxygen_note"):
            lines.append("  " + n["oxygen_note"])
        lines.append("")
    return "\n".join(lines) or "No nights recorded yet."
