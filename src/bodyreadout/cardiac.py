"""Read-only event windows. Keep device clocks, signal quality and gaps visible."""
from contextlib import closing
from datetime import datetime, timezone
from math import ceil, hypot, isfinite
import re
import sqlite3
import time
import zlib
from statistics import pstdev

from pulse_insights.oxygen_summary import series_rows, summary_markers
from pulse_insights.platform_io import is_link
from pulse_insights.workouts import default_db

from . import night, pressure, ring, watch

FRAME_MS = 975  # Listen.java stamps the start of each classification window.
PAGE = 200


def stamp(ms):
    return datetime.fromtimestamp(ms / 1000, timezone.utc).isoformat(timespec="milliseconds")


def instant(value):
    dt = datetime.fromisoformat(value)
    if dt.tzinfo is None or not 1971 <= dt.year <= 2100:
        raise ValueError("Use an ISO 8601 timestamp with Z or a UTC offset.")
    return round(dt.timestamp() * 1000)


def window(start, end):
    a, b = instant(start), instant(end)
    if not 0 < b - a <= 48 * 3600000:
        raise ValueError("Use an increasing window of at most 48 hours.")
    return a, b


def page(key, rows, offset, size=PAGE):
    if offset < 0:
        raise ValueError("Use a nonnegative offset.")
    stop = offset + size
    return {key: rows[offset:stop], "total": len(rows), "next_offset": stop if stop < len(rows) else None}


def cuffs(a, b, offset=0):
    rows, bad = pressure.readings()
    selected = [dict(at=stamp(r["at"]), systolic=r["systolic"], diastolic=r["diastolic"],
                     pulse=r.get("pulse"), irregular=r.get("irregular"), source=r.get("source"))
                for r in reversed(rows) if a <= r["at"] < b]
    return dict(**page("readings", selected, offset), unreadable_files=bad,
                timing="Measurement timestamp only. Irregular is a cuff flag, null if unreported.")


def stages(a, b, offset=0):
    # Deduplicate by original start before selecting overlaps. Keep the true
    # onset of a stage already in progress when the caller's window starts.
    rows, _ = night._stages(watch.FOLDER.parent, 0, 4_000_000_001)
    selected = [dict(start=stamp(round(s*1000)), end=stamp(round(e*1000)), stage=name)
                for s, e, name in rows if s*1000 < b and e*1000 > a]
    return dict(**page("stages", selected, offset), source="Samsung sleep stages",
                awake_segments=sum(r["stage"] == "awake" for r in selected))


def snores(a, b, offset=0):
    frames = night._sounds(watch.FOLDER.parent, (a-FRAME_MS+1)/1000, b/1000)
    events = []
    start = end = None
    scores = []

    def finish():
        if scores:
            events.append(dict(start=stamp(max(a, start)), end=stamp(min(b, end)),
                               frames=len(scores), confidence=round(sum(scores)/len(scores)/10000, 5),
                               peak_score=max(scores)/10000,
                               touches_boundary=start <= a or end >= b))

    for t, score in frames:
        ms = round(t*1000)
        if ms != end or score < night.SNORE:
            finish()
            scores.clear()
        if score >= night.SNORE:
            if not scores:
                start = ms
            scores.append(score)
            end = ms + FRAME_MS
    finish()
    return dict(**page("events", events, offset), scored_frames=len(frames), frame_ms=FRAME_MS,
                threshold=night.SNORE/10000,
                confidence_definition="Mean snoring classifier score (0–1), uncalibrated. "
                "Contiguous positive frames clipped to the window. Missing frames break episodes.")


def _watch_rows(folder, problems, include_signals, *, only=None):
    """Only parse relevant channels. Samsung can deliver earlier reports in a later part."""
    expected = 0
    if is_link(folder):
        raise ValueError("Recording unavailable.")
    for path in sorted(folder.glob("*.gz")):
        try:
            part = int(path.stem)
            problems["missing_parts"] += max(0, part - expected)
            expected = part + 1
            if is_link(path):
                raise ValueError
            meta, body = watch._part(path)
            if meta["session"] != folder.name:
                raise ValueError
            channels = {i: s["id"] for i, s in enumerate(meta["sensors"])}
            selected = {-4, 91000}
            if include_signals:
                selected.update((watch.HEART, watch.ACCELEROMETER, watch.OFF_BODY, 91002, 91003, 91004, 69682))
            if only is not None:
                selected = only
            indices = [-4] + [i for i, kind in channels.items() if kind in selected]
            pattern = r"^(\d+) (" + "|".join(map(str, indices)) + r") ([^\n]+)"
            for match in re.finditer(pattern, body, re.M):
                ms = int(match[1]) // 1_000_000
                i = int(match[2])
                yield ms, i, channels.get(i, i), match[3]
        except (OSError, EOFError, zlib.error, ValueError, KeyError, TypeError):
            problems["damaged_parts"] += 1


def recording(key, epoch, a, b, offset=0, signals=False):
    folder = watch._folder(key, watch.FOLDER)
    ends, reports, pulse, contact, streams, motion = {}, [], [], [], {}, {}
    problems = dict(missing_parts=0, damaged_parts=0, invalid_rows=0)
    for ms, index, kind, data in _watch_rows(folder, problems, signals):
        if ms >= b:
            continue
        try:
            if kind == -4:
                last = int(data.split()[1])
                if last >= ms:
                    ends[ms] = last
            elif kind == 91000:
                status, bpm, n, *pairs = map(int, data.split())
                if n < 0 or len(pairs) != 2*n:
                    raise ValueError
                if n:
                    reports.append((ms, status, pairs))
            elif ms >= a:
                if kind == watch.HEART:
                    quality, bpm = data.split()[:2]
                    if int(quality) > 0 and 0 < float(bpm) <= 250:
                        pulse.append([ms, float(bpm)])
                elif kind == watch.OFF_BODY:
                    contact.append([ms, float(data.split()[1]) == 0])
                elif kind == watch.ACCELEROMETER:
                    size = hypot(*map(float, data.split()[1:4]))
                    if isfinite(size):
                        motion.setdefault((ms-a)//10000, []).append(size)
                else:
                    stream = streams.setdefault(index, dict(sensor_number=index, sensor_id=kind, samples=0,
                                                            first_ms=ms, last_ms=ms))
                    stream["samples"] += 1
                    stream["last_ms"] = ms
        except (ValueError, IndexError, OverflowError):
            problems["invalid_rows"] += 1

    rows, rejected = [], 0
    for ms, status, pairs in sorted(reports):
        last = ends.get(ms)
        if (last if last is not None else ms) < a:
            continue
        count = len(pairs)//2
        timing = "batch" if last is not None else "unknown_span" if count > 4 else "report"
        for i in range(count):
            duration, quality = pairs[2*i:2*i+2]
            if status != 1 or quality != 0 or duration <= 0:
                rejected += 1
            else:
                rows.append([ms, last, timing, i, count, duration])
    result = dict(recording_id=key, started=stamp(epoch), start_ms=a, end_exclusive_ms=b,
                  **page("intervals", rows, offset, 600), rejected=rejected, **problems,
                  columns=["report_ms", "batch_last_report_ms", "timing", "ordinal", "report_count", "interval_ms"],
                  timing_note="Offsets from recording start. No exact beat timestamps. Whole overlapping batches "
                  "are included. Unknown spans match by report time only. Zero-based ordinal gaps indicate exclusions.")
    if signals:
        result.update(pulse=sorted(pulse), off_wrist_changes=sorted(contact), raw_streams=list(streams.values()),
                      motion=[[a+k*10000, round(pstdev(v), 3)] for k, v in sorted(motion.items()) if len(v)>1],
                      signal_note="Pairs of [offset_ms, value] for pulse bpm, off-wrist status and 10 s "
                      "acceleration magnitude SD. ECG and optical samples are available via watch_raw.")
    return result


def intervals(recording_id, start_second, seconds, offset):
    if not (0 <= start_second <= 1e8 and 0 < seconds <= 3600):
        raise ValueError("Use a nonnegative start and up to one hour.")
    folder = watch._folder(recording_id, watch.FOLDER)
    for path in sorted(folder.glob("*.gz")):
        try:
            if is_link(folder) or is_link(path):
                raise ValueError
            meta, _ = watch._part(path)
            if meta["session"] != recording_id:
                raise ValueError
            epoch = meta["epoch_ms"]
        except (OSError, EOFError, zlib.error, ValueError, KeyError):
            continue
        a, b = round(start_second*1000), round((start_second+seconds)*1000)
        if b <= a:
            raise ValueError("Use at least one millisecond.")
        return recording(recording_id, epoch, a, b, offset)
    raise ValueError("Recording unavailable.")


def _watch_window(a, b):
    sessions = []
    for r in watch.recordings():
        epoch = round(r["started"]*1000)
        # The recorder stops after at most 15 hours. Allow a full day for older builds.
        if epoch >= b or epoch + 86400000 < a:
            continue
        record = recording(r["id"], epoch, max(0, a-epoch), b-epoch, signals=True)
        if any(record[k] for k in ("total", "rejected", "pulse", "motion", "raw_streams",
                                    "off_wrist_changes", "damaged_parts", "missing_parts", "invalid_rows")):
            sessions.append(dict(mode=r["mode"], **record))
    return sessions


def _ring_files(a, b):
    return ring.candidates(watch.FOLDER.parent / "ring", a, b)


def _ring_dips(a, b):
    # A summary-only grant can see exactly the dip descriptions from compare_nights.
    result = night._ring(watch.FOLDER.parent, a/1000, b/1000, paths=list(_ring_files(a, b)))
    events = [d for d in result.get("drops_below_90", [])
              if instant(d["at"]) < b and instant(d["at"])+1000*d["seconds"] > a]
    return dict(drops_below_90=events, overlapping_recordings=len(result.get("recordings", [])),
                drops_truncated=result.get("drops_truncated", False),
                note="Summary only. No raw sample access. Missing coverage is unknown.")


def _ring_window(a, b):
    sessions, bad = [], 0
    for path in _ring_files(a, b):
        try:
            r = ring.read(path.parent, path.stem)
            start = r["start"]*1000
        except (ValueError, OSError, OverflowError):
            bad += 1
            continue
        i = max(0, ceil((a-start)/1000))
        stop = min(len(r["rows"]), ceil((b-start)/1000))
        if i < stop:
            sessions.append(dict(recording_id=r["id"], start_second=i, at=stamp(start+i*1000),
                                 samples=[[*r["rows"][j], r["flags"][j]] for j in range(i, stop)]))
    return dict(recordings=sessions, unreadable_files=bad, columns=["spo2_pct", "pulse_bpm", "flags"],
                timing="One row per second from at, using the ring clock. Invalid values are null.")


def _cuff_ring_samples(start, stop):
    home = watch.FOLDER.parent
    rows, damaged = ring.phone_window(home, start, stop)
    recorded, bad, _ = ring.recorded_window(home, start, stop)
    phone, fallback = ring.second_metrics(rows, recorded, start, 0, (stop-start+999)//1000)
    return phone, fallback, damaged + bad


def cuff_ring_comparison(offset: int = 0) -> dict:
    """One irregular-flagged cuff reading and three 60-second ring summaries, newest first.
    Offset 0 is the latest flag. Follow next_offset for older flags. The middle minute
    is centered on the stored cuff timestamp. Actual inflation and beat times are unknown.
    Averages weight observed seconds equally. Never infer rhythm from these summaries."""
    if type(offset) is not int or offset < 0:
        raise ValueError("Choose a nonnegative flag offset.")
    readings, bad = pressure.readings()
    flags = [r for r in reversed(readings) if r.get("irregular") is True]
    result = dict(total=len(flags), offset=offset, next_offset=offset+1 if offset+1 < len(flags) else None,
                  unreadable_cuff_files=bad, unreadable_ring_files=0, cuff=None, windows=[],
                  timing="Cuff timestamp only. Phone receipt times take precedence over ring file times "
                         "per second and metric. Clocks may differ. Gaps are unknown. This is not an ECG.")
    if offset >= len(flags):
        return result
    r = flags[offset]
    t = r["at"]
    now = time.time_ns() // 1_000_000
    start, end = t - 90000, t + 90000
    result["cuff"] = dict(at=stamp(t), systolic=r["systolic"], diastolic=r["diastolic"],
                          pulse=r.get("pulse"), irregular=True)
    stop = min(end, now+1)
    if stop > start:
        phone, files, damaged = _cuff_ring_samples(start, stop)
        result["unreadable_ring_files"] = damaged
    else:
        phone, files = ({}, {}), ({}, {})
    for begin, label in zip((0, 60, 120), ("before", "near", "after")):
        a = start + begin*1000
        b = a + 60000
        result["windows"].append(dict(
            phase=label, start=stamp(a), end_exclusive=stamp(b),
            state="pending" if now < a else "collecting" if now < b else "elapsed",
            pulse_bpm=ring.metric_summary(phone[1], files[1], begin, 60),
            spo2_pct=ring.metric_summary(phone[0], files[0], begin, 60)))
    return result


def _samsung_oxygen(a, b):
    home = watch.FOLDER.parent
    _, blocks = night._stages(home, a/1000, b/1000)
    points, spot = {}, {}
    for doc in night._documents(home / "oxygen", "*.json"):
        target = spot if doc.get("kind", "").startswith("watch-spot") else points
        for t, v, *_ in doc.get("records", ()):
            target[t] = v
    omit = summary_markers(sorted(points), blocks)
    rows = [dict(start=stamp(s), end=stamp(e), mean_pct=v, min_pct=lo, max_pct=hi)
            for s, e, v, lo, hi in series_rows(home) if s < b and e > a and 0 < v <= 100]
    samples = [dict(at=stamp(t), spo2_pct=v) for t, v in sorted(points.items())
               if a <= t < b and t not in omit and 0 < v <= 100]
    return dict(intervals=rows, samples=samples,
                spot_checks=[dict(at=stamp(t), spo2_pct=v) for t, v in sorted(spot.items()) if a <= t < b],
                note="Interval statistics cover the entire source interval. Possible sleep summaries omitted.")


def _training(a, b):
    path = default_db(watch.FOLDER.parent)
    if not path.is_file():
        return dict(status="no database", sessions=[])
    rows = []
    with closing(sqlite3.connect(path.absolute().as_uri()+"?mode=ro", uri=True, timeout=1)) as db:
        for wid, kind, start, end in db.execute(
                "SELECT id,kind,started_at,ended_at FROM workouts WHERE started_at < ? AND ended_at > ?",
                (b/1000, a/1000)):
            samples = db.execute("SELECT t,heart_rate FROM samples WHERE workout_id=? AND t>=? AND t<? "
                                 "AND t<=? AND heart_rate IS NOT NULL ORDER BY t", (wid, a/1000, b/1000, end))
            rows.append(dict(id=wid, kind=kind, start=stamp(start*1000), end=stamp(end*1000),
                             pulse=[[stamp(t*1000), v] for t, v in samples]))
        if db.execute("SELECT 1 FROM sqlite_master WHERE name='strength_sessions'").fetchone():
            for wid, start, end in db.execute(
                    "SELECT id,started_at,ended_at FROM strength_sessions WHERE started_at < ? AND ended_at > ?",
                    (b/1000, a/1000)):
                rows.append(dict(id=f"s{wid}", kind="strength", start=stamp(start*1000), end=stamp(end*1000)))
    return dict(status="completed workouts", sessions=sorted(rows, key=lambda r: r["start"]))


# Every section requires its own approved readers. Check before any I/O.
SOURCES = {
    "pressure": ({"pressure_readings"}, cuffs),
    "sleep": ({"sleep_stages"}, stages),
    "snoring": ({"snoring_events"}, snores),
    "watch": ({"heartbeat_intervals", "watch_recordings", "watch_raw"}, _watch_window),
    "ring": ({"ring_recordings", "ring_raw"}, _ring_window),
    "samsung_oxygen": ({"sleep_stages", "compare_nights"}, _samsung_oxygen),
    "exercise": ({"list_workouts", "workout_minutes"}, _training),
}


def available_sources(readers):
    available = {k: fn for k, (required, fn) in SOURCES.items() if required <= readers.keys()}
    if "ring" not in available and "compare_nights" in readers:
        available["ring"] = _ring_dips
    return available


def read_context(available, a, b):
    signals, unavailable = {}, []
    for name, read in available.items():
        try:
            signals[name] = read(a, b)
        except (OSError, EOFError, zlib.error, ValueError, KeyError, TypeError, OverflowError, sqlite3.Error):
            unavailable.append(name)
    return dict(signals=signals, unavailable=unavailable)


def context_tools(readers):
    if not {"pressure_readings", "heartbeat_intervals", "sleep_stages", "snoring_events"}.intersection(readers):
        return ()
    available = available_sources(readers)
    if not available:
        return ()

    def cardiac_event_context(at: str, radius_seconds: int = 120) -> dict:
        """Signals around an event. Supply ISO 8601 at with UTC offset and 1–300 seconds on each side.
        Times use recorded device clocks, without drift correction. Missing data is unknown. Batch spans
        describe report timing only. Coincidence does not establish arrhythmia or causation."""
        if not 1 <= radius_seconds <= 300:
            raise ValueError("Use a radius of 1 to 300 seconds.")
        t = instant(at)
        a, b = t-radius_seconds*1000, t+radius_seconds*1000
        return dict(at=stamp(t), start=stamp(a), end_exclusive=stamp(b), **read_context(available, a, b))

    cardiac_event_context.__doc__ += "\nEnabled sources: " + ", ".join(available)
    return (cardiac_event_context,)
