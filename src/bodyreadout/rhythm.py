"""Descriptive watch interval review, shared by desktop and phone MCP. No classifier."""

from collections import Counter, defaultdict
from datetime import datetime, timedelta
from functools import lru_cache
from math import hypot, isfinite
from statistics import median
import time
import zlib

from pulse_insights.platform_io import is_link
from . import cardiac, watch

NOTE = (
    "Exploratory review only. Windows are report spans, not beat times or arrhythmia duration. "
    "No ECG diagnosis. Missing or excluded measurements are unknown. Device clocks can differ."
)
METHOD = (
    "Review windows have at least 12 usable intervals, 80% usable, valid batch intervals totaling "
    ">=70% of batch span, acceleration SD <=0.5 m/s² with at least 5 samples "
    "in every covered 10 s bin, and no reported off-wrist time. At least 3 and 10% of valid "
    "adjacent pairs change by >=20% of the median interval. Descriptive thresholds only. "
    "One window per Samsung batch or up to 30 s of separate reports. Windows are not episodes."
)


def _files(folder):
    return tuple(
        (p.name, p.stat().st_size, p.stat().st_mtime_ns)
        for p in sorted(folder.glob("*.gz"))
        if not is_link(p)
    )


def _motion(data):
    x, y, z = map(float, data.split()[1:4])
    v = hypot(x, y, z)
    if not isfinite(v):
        raise ValueError
    return v


def _groups(reports, ends):
    """Keep every aggregate intact. Split individual reports at gaps or half-minute boundaries."""
    group = []
    last = -1
    for ms, pairs in sorted(reports.items()):
        if pairs is None:
            if group:
                yield group[0][0], last, "reports", [v for _, seq in group for v in seq]
                group = []
            continue
        stop = ends.get(ms)
        aggregated = stop is not None or len(pairs) > 4
        if group and (aggregated or ms - last > 2500 or ms - group[0][0] >= 30000):
            yield group[0][0], last, "reports", [v for _, seq in group for v in seq]
            group = []
        if aggregated:
            yield ms, stop if stop is not None else ms, "batch" if stop is not None else "unknown", pairs
        else:
            group.append((ms, pairs))
        last = ms
    if group:
        yield group[0][0], last, "reports", [v for _, seq in group for v in seq]


def _window(start, end, kind, values, movement, off):
    good = [v for v in values if v]
    row = dict(start=start, end=end, timing=kind, valid=len(good), rejected=len(values) - len(good))

    def skip(reason):
        return dict(row, excluded=reason)

    if kind == "unknown" or end - start > 600000:
        return skip("uncertain_timing")
    if kind == "batch" and sum(good) < 0.7 * (end - start):
        return skip("sparse_batch")
    if len(good) < 12 or len(good) < 0.8 * len(values):
        return skip("insufficient_intervals")
    if any(lo <= end and hi >= start for lo, hi in off):
        return skip("off_wrist")
    bins = [movement.get(i) for i in range(start // 10000, end // 10000 + 1)]
    if any(sd is None for sd in bins):
        return skip("missing_motion")
    if max(bins) > 0.5:
        return skip("motion")
    middle = median(good)
    # Retain ordinal holes: never compare the beats on opposite sides of a rejection.
    changes = [abs(a - b) for a, b in zip(values, values[1:]) if a and b]
    large = sum(delta * 5 >= middle for delta in changes)
    return dict(
        row,
        median_ms=middle,
        pairs=len(changes),
        large_changes=large,
        largest_change_ms=max(changes, default=None),
        max_motion_sd=round(max(bins), 3),
        review=large >= 3 and large * 10 >= len(changes),
    )


@lru_cache(maxsize=48)
def _scan(folder, fingerprint, ecg_only):
    # Only derived counts and quality statistics live in memory. Changed parts invalidate the entry.
    issues = Counter()
    reports, ends, acceleration, contact, leads = {}, {}, {}, [], {}
    kinds = {91002} if ecg_only else {91000, 91002, watch.ACCELEROMETER, watch.OFF_BODY}
    for ms, index, kind, data in cardiac._watch_rows(folder, issues, False, only=kinds):
        try:
            if kind == 91002:
                _, voltage, sequence, lead = map(float, data.split())
                if not all(map(isfinite, (voltage, sequence, lead))):
                    raise ValueError
                record = leads.setdefault(
                    index,
                    dict(
                        first=ms, last=ms, samples=0, contact_packets=0, other_packets=0, sequence_breaks=0
                    ),
                )
                record["last"] = max(ms, record["last"])
                record["samples"] += 1
                if sequence >= 0:
                    if "seq" in record and (record["seq"] + 1) % 256 != sequence:
                        record["sequence_breaks"] += 1
                    record["seq"] = sequence
                    record["contact_packets" if lead == 0 else "other_packets"] += 1
            elif kind == -4:
                stop = int(data.split()[1])
                if stop >= ms:
                    ends[ms] = stop
            elif kind == 91000:
                status, _, count, *pairs = map(int, data.split())
                if count < 0 or len(pairs) != count * 2:
                    raise ValueError
                if count or status != 1:
                    if ms in reports:
                        issues["duplicate_reports"] += 1
                        continue
                    reports[ms] = (
                        [
                            v if status == 1 and q == 0 and v > 0 else None
                            for v, q in zip(pairs[::2], pairs[1::2])
                        ]
                        if count
                        else None
                    )
            elif kind == watch.ACCELEROMETER:
                magnitude = _motion(data)
                stats = acceleration.setdefault(ms // 10000, [0, 0.0, 0.0])
                stats[0] += 1
                stats[1] += magnitude
                stats[2] += magnitude * magnitude
            elif kind == watch.OFF_BODY:
                contact.append((ms, float(data.split()[1]) == 0))
        except (ValueError, IndexError, OverflowError):
            issues["invalid_rows"] += 1
    motion = {i: max(0, ss / n - (s / n) ** 2) ** 0.5 for i, (n, s, ss) in acceleration.items() if n >= 5}
    off = []
    for ms, away in sorted(contact):
        if away and (not off or off[-1][1] is not None):
            off.append([ms, None])
        elif not away and off and off[-1][1] is None:
            off[-1][1] = ms
    if off and off[-1][1] is None:
        off[-1][1] = float("inf")
    windows = [_window(*g, motion, off) for g in _groups(reports, ends)]
    for record in leads.values():
        record.pop("seq", None)
    return windows, leads, +issues


def _history(days, ecg_only=False, margin_ms=0, focus=None):
    if type(days) is not int or not 1 <= days <= 90:
        raise ValueError("Choose 1 to 90 local calendar days.")
    now = time.time_ns() // 1000000
    today = datetime.fromtimestamp(now / 1000).date()
    start = datetime.combine(today - timedelta(days=days - 1), datetime.min.time())
    lo = round(start.timestamp() * 1000)
    windows, ecgs, issues = [], [], Counter()
    for r in watch.recordings():
        epoch = round(r["started"] * 1000)
        if focus and (epoch > focus[1] or epoch + 86400000 < focus[0]):
            continue
        if epoch > now or epoch + 86400000 < lo - margin_ms:
            continue
        try:
            folder = watch._folder(r["id"], watch.FOLDER)
            if is_link(folder):
                raise ValueError
            files = _files(folder)
            if not files:
                raise ValueError
            # Direct waveforms are research sessions. Inspect the header to skip long non-ECG sessions.
            if ecg_only:
                meta, _ = watch._part(folder / files[0][0])
                if not any(s["id"] == 91002 for s in meta["sensors"]):
                    continue
            blocks, leads, bad = _scan(folder, files, ecg_only)
        except (OSError, ValueError, KeyError, TypeError, EOFError, OverflowError, zlib.error):
            issues["unreadable_sessions"] += 1
            continue
        issues.update(bad)
        for block in blocks:
            if epoch + block["start"] <= now and (
                epoch + block["start"] >= lo or (margin_ms and epoch + block["end"] >= lo - margin_ms)
            ):
                windows.append(
                    dict(
                        block,
                        recording_id=r["id"],
                        mode=r["mode"],
                        start=epoch + block["start"],
                        end=epoch + block["end"],
                    )
                )
        for index, e in leads.items():
            if epoch + e["first"] <= now and (
                epoch + e["first"] >= lo or (margin_ms and epoch + e["last"] >= lo - margin_ms)
            ):
                ecgs.append(
                    dict(
                        recording_id=r["id"],
                        sensor_number=index,
                        at=cardiac.stamp(epoch + e["first"]),
                        last_sample=cardiac.stamp(epoch + e["last"]),
                        issues=dict(bad),
                        **{k: v for k, v in e.items() if k not in ("first", "last")},
                    )
                )
    meta = dict(
        from_local_date=str(start.date()), through=cardiac.stamp(now), issues=dict(issues), note=NOTE
    )
    return (
        meta,
        sorted(windows, key=lambda w: -w["start"]),
        sorted(ecgs, key=lambda e: e["at"], reverse=True),
    )


def _stats(rows):
    usable = [w for w in rows if "excluded" not in w]
    flags = sum(w["review"] for w in usable)
    # Sum report spans, not elapsed time in a presumed rhythm.
    assessed_seconds = sum(w["end"] - w["start"] for w in usable) / 1000
    return dict(
        windows=len(rows),
        assessed_report_seconds=assessed_seconds,
        assessed=len(usable),
        review_windows=flags,
        review_pct=round(100 * flags / len(usable), 2) if usable else None,
        valid_intervals=sum(w["valid"] for w in rows),
        rejected_intervals=sum(w["rejected"] for w in rows),
        excluded=dict(Counter(w["excluded"] for w in rows if "excluded" in w)),
    )


def rhythm_summary(days: int = 7) -> dict:
    """Descriptive interval coverage and high-variation window count, 1–90 local days. No diagnosis."""
    info, rows, _ = _history(days)
    return dict(info, method=METHOD, **_stats(rows))


def rhythm_trends(days: int = 14) -> dict:
    """Daily window counts by local report start. Compare assessed denominators. Missing dates are unknown."""
    info, rows, _ = _history(days)
    daily = defaultdict(list)
    for row in rows:
        daily[str(datetime.fromtimestamp(row["start"] / 1000).date())].append(row)
    return dict(info, method=METHOD, days=[dict(date=d, **_stats(daily[d])) for d in sorted(daily)])


def rhythm_events(days: int = 7, offset: int = 0) -> dict:
    """High-variation watch report spans, newest first, 25 per page. No exact beat times or diagnoses."""
    if offset < 0:
        raise ValueError("Use a nonnegative offset.")
    info, rows, _ = _history(days)
    events = [
        dict(w, start=cardiac.stamp(w["start"]), end=cardiac.stamp(w["end"]))
        for w in rows
        if w.get("review")
    ]
    return dict(info, method=METHOD, coverage=_stats(rows), **cardiac.page("events", events, offset, 25))


def ecg_recordings(days: int = 30, offset: int = 0) -> dict:
    """Watch ECGs with contact packet counts and sequence breaks. Use watch_raw for samples. No classification."""
    if offset < 0:
        raise ValueError("Use a nonnegative offset.")
    info, _, ecgs = _history(days, True)
    return dict(info, **cardiac.page("recordings", ecgs, offset, 25))


def _compact(signals):
    """Bound outputs. Keep interval/spot semantics, timestamps and missing data separate."""
    result = {}
    for name, data in signals.items():
        if name == "pressure":
            result[name] = dict(
                readings=data["readings"][:10],
                total=data["total"],
                unreadable_files=data["unreadable_files"],
            )
        elif name == "exercise":
            result[name] = [{k: v for k, v in s.items() if k != "pulse"} for s in data["sessions"][:8]]
        elif name == "sleep":
            result[name] = data["stages"][:10]
        elif name == "snoring":
            result[name] = dict(events=data["total"], scored_frames=data["scored_frames"])
        elif name == "samsung_oxygen":
            result[name] = {
                k: dict(count=len(data[k]), first=data[k][:3])
                for k in ("samples", "intervals", "spot_checks")
            }
        elif name == "ring" and "recordings" in data:
            values = [
                v for s in data["recordings"] for v, _, flag in s["samples"] if not flag and v is not None
            ]
            result[name] = dict(
                recordings=len(data["recordings"]),
                valid_spo2_samples=len(values),
                min_spo2_pct=min(values, default=None),
                unreadable_files=data["unreadable_files"],
            )
        elif name == "ring":
            result[name] = dict(
                overlapping_recordings=data["overlapping_recordings"],
                dips=data["drops_below_90"][:5],
                truncated=data["drops_truncated"] or len(data["drops_below_90"]) > 5,
                summary_only=True,
            )
    return result


def tools(readers):
    """Keep derived reports within the existing, individually granted read scopes."""
    if not cardiac.SOURCES["watch"][0] <= readers.keys():
        return ()
    sources = {k: v for k, v in readers.items() if k != "heartbeat_intervals"}
    anchors = ["ecg", "variation"]
    if "pressure_readings" in readers:
        anchors.append("cuff")

    def rhythm_correlations(
        source: str = "ecg", days: int = 7, radius_seconds: int = 90, offset: int = 0
    ) -> dict:
        """Match a page of ECGs, variation windows or flagged cuff times to approved sensors by time.
        1–90 days, radius 1–300 s. This is time overlap only. For detail use cardiac_event_context.
        An overlapping report span does not locate a beat. No causal or diagnostic inference."""
        if source not in anchors or not 1 <= radius_seconds <= 300 or offset < 0:
            raise ValueError("Check source, radius and offset.")
        info, windows, ecgs = _history(days, margin_ms=radius_seconds * 1000)
        lo = round(datetime.fromisoformat(info["from_local_date"]).timestamp() * 1000)
        if source == "ecg":
            records = [
                (cardiac.instant(e["at"]), cardiac.instant(e["last_sample"]), e)
                for e in ecgs
                if cardiac.instant(e["at"]) >= lo
            ]
        elif source == "variation":
            records = [
                (
                    w["start"],
                    w["end"],
                    dict(
                        recording_id=w["recording_id"], large_changes=w["large_changes"], pairs=w["pairs"]
                    ),
                )
                for w in windows
                if w["start"] >= lo and w.get("review")
            ]
        else:
            rows, bad = cardiac.pressure.readings()
            info["unreadable_cuff_files"] = bad
            records = [
                (r["at"], r["at"], dict(pulse=r.get("pulse"), irregular=True))
                for r in reversed(rows)
                if lo <= r["at"] <= cardiac.instant(info["through"]) and r.get("irregular") is True
            ]
        page = cardiac.page("matches", records, offset, 5)
        matches = []
        for start, end, event in page["matches"]:
            # Use the whole report span, extended on both sides. Never use a synthetic beat timestamp.
            if end < start or end - start > 600000:
                matches.append(dict(anchor=event, unavailable=["invalid report span"]))
                continue
            a, b = start - radius_seconds * 1000, end + radius_seconds * 1000
            other = cardiac.read_context(available, a, b)
            nearby = [w for w in windows if w["start"] < b and w["end"] >= a]
            capture = [
                e for e in ecgs if cardiac.instant(e["at"]) < b and cardiac.instant(e["last_sample"]) >= a
            ]
            matches.append(
                dict(
                    start=cardiac.stamp(start),
                    end=cardiac.stamp(end),
                    anchor=event,
                    window_start=cardiac.stamp(a),
                    window_end_exclusive=cardiac.stamp(b),
                    ecgs=capture[:5],
                    ecg_count=len(capture),
                    intervals=_stats(nearby),
                    signals=_compact(other["signals"]),
                    unavailable=other["unavailable"],
                )
            )
        page["matches"] = matches
        return dict(info, source=source, method=METHOD, **page)

    available = cardiac.available_sources(sources)
    rhythm_correlations.__doc__ += "\nAllowed source values: " + ", ".join(anchors)
    return rhythm_events, rhythm_summary, rhythm_trends, ecg_recordings, rhythm_correlations
