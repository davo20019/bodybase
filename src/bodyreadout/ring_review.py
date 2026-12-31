"""Read-only review of a single completed O2Ring S file, on its original clock."""
from bisect import bisect_left
from statistics import median

from pulse_insights import air_summary
from . import night, ring

PAGE = 20


def runs(record):
    start = None
    for i, value in enumerate(record["oxygen"]):
        if 50 <= value < 90:
            if start is None:
                start = i
        elif start is not None:
            yield start, i
            start = None
    if start is not None:
        yield start, len(record["oxygen"])


def pulse(samples):
    usable = [v for v in samples if 25 <= v <= 220]
    return dict(median_bpm=median(usable) if usable else None, usable_seconds=len(usable))


def dip(record, a, b):
    t = record["start"]
    oxygen, hr = record["oxygen"], record["pulse"]
    values = oxygen[a:b]
    flags = record["flags"][a:b]
    low = min(values)
    i = a + values.index(low)
    motion = sum(bool(f & 63) for f in flags)
    side = oxygen[max(0, a-5):a] + oxygen[b:b+5]
    warnings = []
    if motion:
        warnings.append("Movement during dip")
    if b-a == 1:
        warnings.append("Single second")
    if len(side) < 10 or any(not 50 <= v <= 100 for v in side):
        warnings.append("Incomplete surrounding oxygen readings")
    if any(not 25 <= v <= 220 for v in hr[a:b]):
        warnings.append("Incomplete pulse readings")
    return dict(start_second=a, at=ring.local(t+a), end_exclusive=ring.local(t+b), seconds=b-a,
                lowest=low, lowest_at=ring.local(t+i), seconds_at_lowest=values.count(low),
                lowest_status=ring.reason(low, record["flags"][i]),
                filtered_seconds=flags.count(0), motion_seconds=motion,
                peak_motion=max((f & 63)*2 for f in flags),
                oxygen_reminder_seconds=sum(bool(f & 128) for f in flags),
                pulse_reminder_seconds=sum(bool(f & 64) for f in flags),
                pulse=dict(before=pulse(hr[max(0,a-30):a]), during=pulse(hr[a:b]), after=pulse(hr[b:b+30])),
                quality_notes=warnings)


def context(home, record, intervals, events):
    if not events:
        return
    t = record["start"]
    start, stop = t + intervals[0][0], t + intervals[-1][1]
    stages, _ = night._stages(home, start, stop)
    frames = night._sounds(home, start-0.975, stop)
    times = [s for s, _ in frames]
    days = air_summary.recent(home, None)
    try:
        import cpap
    except ImportError:  # The light desktop installation has no waveform reader.
        cpap = None
    for row, (a, b) in zip(events, intervals):
        left, right = t+a, t+b
        row["sleep_stages"] = sorted({stage for s, e, stage in stages if s < right and e > left}) or None
        scores = frames[bisect_left(times, left-0.974):bisect_left(times, right)]
        row["possible_snoring"] = any(v >= night.SNORE for _, v in scores) if scores else None
        day = next((d for d in days if d["period_start"] <= left*1000 < d["period_end"]), None)
        # Air11 has daily AHI and aligned live signals, no timestamped apnea labels.
        # Never interpolate a daily AHI into individual apnea events.
        samples = None
        if cpap is not None:
            samples = sum(any(v is not None for v in values.values())
                          for _, values in cpap.samples(home, round(left*1000), round(right*1000)))
        row["cpap"] = dict(therapy_day=day["date"] if day else None, aligned_signal_samples=samples,
                           timed_events=None)


def review(home, recording_id, offset=0):
    if type(offset) is not int or offset < 0:
        raise ValueError("Use a nonnegative dip offset.")
    record = ring.read(home / "ring", recording_id)
    info = ring.describe(record)
    intervals = list(runs(record))
    page = intervals[offset:offset+PAGE]
    events = [dip(record, a, b) for a, b in page]
    context(home, record, page, events)
    return dict(recording=info, dips=events, total=len(intervals),
                next_offset=offset+PAGE if offset+PAGE < len(intervals) else None,
                method="One-second samples in 50–100%. Strict filter excludes any movement or reminder. "
                       "Minimum times are first occurrences on the ring clock. Ends are exclusive. "
                       "Pulse medians use in-range readings during and up to 30 s on either side. "
                       "Clocks may differ. Motion alone does not establish accuracy. "
                       "CPAP summaries and signals do not timestamp apnea events. Missing context is unknown.")


def summary(info):
    def line(name, data):
        low, seconds = data["lowest"], data["seconds_below_90"]
        if low is None:
            return name + " · no usable readings"
        when = " at " + data["lowest_at"][11:19] if data.get("lowest_at") else ""
        return f"{name} · {low}%{when} · {seconds} s below 90%"
    return "\n".join([line("Device", info["ring_summary"]), line("In range", info["unfiltered"]),
                      line("Strict", info["filtered"]), info["reconciliation"]["explanation"]])


def text(report):
    lines = [summary(report["recording"]), report["method"]]
    for event in report["dips"]:
        hr = [v["median_bpm"] for v in event["pulse"].values()]
        snore = {None: "unknown", True: "possible", False: "none detected"}[event["possible_snoring"]]
        stage = ", ".join(event["sleep_stages"] or ["unknown"])
        signals = event["cpap"]["aligned_signal_samples"]
        lines.extend(["", f'{event["at"][:10]}  {event["at"][11:19]} – {event["end_exclusive"][11:19]}  ({event["seconds"]} s)',
                      f'{event["lowest"]}% at {event["lowest_at"][11:19]} · {event["filtered_seconds"]} s in strict result',
                      f'Movement {event["motion_seconds"]} s · Oxygen reminder {event["oxygen_reminder_seconds"]} s · Pulse reminder {event["pulse_reminder_seconds"]} s',
                      "Pulse before / during / after  " + " / ".join("–" if h is None else str(h) for h in hr) + " bpm",
                      f'Stage {stage} · Snoring {snore} · CPAP signal samples {signals if signals is not None else "unknown"}',
                      " · ".join(event["quality_notes"]) or "No quality warnings. Accuracy unverified."])
    if not report["total"]:
        lines.append("No in-range samples below 90%.")
    return "\n".join(lines)
