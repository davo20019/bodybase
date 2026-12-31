"""Read-only cuff event review. Association, temporal overlap and quality are separate."""

from collections import Counter
import json
import math
import re
from statistics import median, pstdev
import uuid
import zlib

from pulse_insights.platform_io import is_link
from . import cardiac, pressure, rhythm, ring, watch

NOTE = (
    "Experimental comparison only. A timestamp is not the inflation interval. "
    "Watch intervals and optical pulses can share the same sensor. Wrist motion does not "
    "measure cuff fit. A later ECG cannot establish what happened during inflation."
)
BAD = (
    OSError,
    ValueError,
    KeyError,
    TypeError,
    AttributeError,
    EOFError,
    zlib.error,
    OverflowError,
)


def _side(folder, group, at):
    path = folder / group / f"{at}.json"
    try:
        if (
            is_link(folder)
            or is_link(path.parent)
            or is_link(path)
            or path.stat().st_size > 4096
        ):
            return {}
        obj = json.loads(path.read_bytes())
        return obj if isinstance(obj, dict) and obj.get("at") == at else {}
    except BAD:
        return {}


def _flag(q, mask):
    features, status = q.get("features"), q.get("status")
    if type(features) is not int:
        return "support unknown"
    if not features & mask:
        return "unsupported"
    if type(status) is not int:
        return "missing"
    return "flagged" if status & mask else "clear"


def _context(folder, at):
    q = _side(folder, "quality", at)
    sides = {
        k: q[k] if q.get(k) in ("left", "right") else "unknown"
        for k in ("cuff", "watch", "ring")
    }
    info = dict(
        placement=sides,
        movement=_flag(q, 1),
        fit=_flag(q, 2),
        irregular_support=_flag(q, 4),
        intermediate_available=q.get("intermediate")
        if type(q.get("intermediate")) is bool
        else None,
    )
    if type(q.get("received")) is int:
        info["receipt_delay_ms"] = q["received"] - at
    sid, start = q.get("session"), q.get("start")
    if (
        not isinstance(sid, str)
        or not re.fullmatch("[0-9a-f]{32}", sid)
        or type(start) is not int
    ):
        return info, None, None
    bounds = _side(folder, "bounds", start)
    end = bounds.get("end")
    if (
        bounds.get("session") == sid
        and type(end) is int
        and 0 < end - start <= 180000
        and start - 1000 <= at <= end + 1000
    ):
        return info, str(uuid.UUID(sid)), (start, end)
    return info, str(uuid.UUID(sid)), None


def _watch_session(sid):
    if not sid:
        return None, None
    try:
        folder = watch._folder(sid, watch.FOLDER)
        path = folder / "0000000.gz"
        if is_link(folder) or is_link(path):
            raise ValueError
        meta, body = watch._part(path)
        if (
            meta["session"] != sid
            or meta["mode"] != "research"
            or meta.get("final") is not True
            or meta["part"] != 0
            or not body.strip().endswith(" -2 0 1")
        ):
            raise ValueError
        return meta, folder
    except BAD:
        return None, None


def _signal(folder, epoch, a, b):
    """Describe captured values. Never join pulse peaks across missing data."""
    problems = Counter()
    ppg, acc, contact = [], [], []
    for ms, _, kind, raw in cardiac._watch_rows(
        folder, problems, True, only={1, 34, 91004}
    ):
        t = epoch + ms
        if t >= b:
            continue
        try:
            v = raw.split()
            if kind == 34:
                contact.append((t, float(v[1]) == 0))
            elif t >= a and kind == 1:
                acc.append((t, rhythm._motion(raw)))
            elif (
                t >= a
                and kind == 91004
                and int(v[0]) == 0
                and math.isfinite(float(v[1]))
            ):
                ppg.append((t, float(v[1])))
        except (ValueError, IndexError, OverflowError):
            problems["bad_samples"] += 1
    off = None
    for t, away in sorted(contact):
        if t <= a or off is None:
            off = away
        elif away:
            off = True
    peaks = []
    intervals = []
    previous = None
    run = []
    gaps = 0
    for t, v in sorted(ppg):
        if run and not 0 < t - run[-1][0] <= 80:
            gaps += 1
            previous = None
            run = []
        run.append((t, v))
        if len(run) < 9:
            continue
        window = run[-9:]
        center, level = window[4]
        if level > max(x for j, (_, x) in enumerate(window) if j != 4) and (
            previous is None or center - previous >= 300
        ):
            if previous is not None and center - previous <= 2000:
                intervals.append(center - previous)
            previous = center
            peaks.append(center)
    return dict(
        motion_samples=len(acc),
        motion_sd=round(pstdev(x for _, x in acc), 3) if len(acc) > 1 else None,
        reported_off_wrist=off,
        optical_samples=len(ppg),
        optical_gaps=gaps,
        optical_observed_ms=sum(
            min(40, max(0, y[0] - x[0])) for x, y in zip(ppg, ppg[1:])
        ),
        optical_candidate_peaks=len(peaks),
        optical_candidate_median_ms=median(intervals) if len(intervals) >= 4 else None,
        optical_candidate_range_ms=[min(intervals), max(intervals)]
        if len(intervals) >= 4
        else None,
        issues=dict(+problems),
    )


def _evidence(sid, bounds, context, windows):
    if not sid:
        return {"state": "no dedicated session"}
    meta, folder = _watch_session(sid)
    if not meta:
        return {"state": "recording unavailable or pending"}
    timing = meta.get("cuffCapture", {})
    error, offset = timing.get("uncertaintyMs"), timing.get("offsetMs")
    if (
        not bounds
        or type(error) is not int
        or not 0 <= error <= 752
        or type(offset) is not int
        or abs(offset) > 45000
        or timing.get("truncated") is not False
    ):
        # Data may still be useful. Summarize the recording without attributing it to inflation.
        epoch = meta["epoch_ms"]
        return {
            "state": "timing or coverage uncertain",
            "entire_capture": _signal(folder, epoch, epoch, epoch + 181000),
        }
    a, b = bounds[0] + error, bounds[1] - error
    if a >= b:
        return {"state": "uncertainty exceeds window"}
    epoch = meta["epoch_ms"] + offset
    signal = _signal(folder, epoch, a, b)
    batches = [
        w
        for w in windows
        if w["recording_id"] == sid
        and w["start"] + offset < b
        and w["end"] + offset >= a
    ]
    inside = [w for w in batches if a <= w["start"] + offset and w["end"] + offset < b]
    usable = [w for w in inside if "excluded" not in w]
    changes = sum(w["large_changes"] for w in usable)
    timing_ok = bool(usable) and sum(w["end"] - w["start"] for w in usable) >= 0.7 * (
        b - a
    )
    p = context["placement"]
    confounded = p["cuff"] == p["watch"] or "unknown" in (p["watch"], p["cuff"])
    quality_issue = bool(
        signal["issues"] or signal["reported_off_wrist"] or not signal["motion_samples"]
    )
    if any(w.get("excluded") == "motion" for w in batches):
        state = "movement during watch reports"
    elif confounded:
        state = "same arm or unknown placement"
    elif quality_issue or not usable:
        state = "insufficient signal coverage"
    elif changes:
        state = "watch interval variation observed"
    elif timing_ok and len(usable) == len(batches):
        state = "no large changes in assessed intervals"
    else:
        state = "partial coverage"
    return dict(
        state=state,
        offset_ms=offset,
        uncertainty_ms=error,
        window_ms=b - a,
        partial_reports=len(batches) - len(inside),
        intervals=rhythm._stats(inside),
        large_changes=changes,
        largest_change_ms=max(
            (w.get("largest_change_ms") or 0 for w in usable), default=None
        ),
        **signal,
    )


def _association(folder, at, ecgs, bounds):
    link = _side(folder, "ecg", at)
    key = link.get("session")
    exact = None
    if key and isinstance(key, str):
        meta, _ = _watch_session(key)
        if (
            meta
            and len(meta["sensors"]) == 1
            and meta["sensors"][0].get("type") == "samsung.sdk.ecg"
        ):
            exact = key
    nearby = []
    linked = None
    for ecg in ecgs:
        start = cardiac.instant(ecg["at"])
        end = cardiac.instant(ecg["last_sample"])
        a, b = bounds or (at, at)
        if ecg["recording_id"] != exact and (start > b + 60000 or end < a - 60000):
            continue
        phase = (
            ("after" if start >= b else "before" if end < a else "overlap")
            if bounds
            else "timestamp only"
        )
        row = dict(ecg, delay_from_cuff_ms=start - at, relative_to_markers=phase)
        if ecg["recording_id"] == exact:
            linked = row
        elif len(nearby) < 5:
            nearby.append(row)
    return dict(
        linked=linked,
        requested=bool(link),
        nearby_only=nearby,
        timing="Device clock comparison. Nearby recordings may also appear beside another reading.",
    )


def investigate(
    offset=0, *, ring_access=False, ecg_access=False, imported=False, limit=30
):
    if (
        type(offset) is not int
        or offset < 0
        or type(limit) is not int
        or not 1 <= limit <= 100
    ):
        raise ValueError("Choose a nonnegative offset and 1 to 100 comparisons.")
    rows, bad = pressure.readings()
    rows.reverse()
    out = dict(total=len(rows), offset=offset, note=NOTE, unreadable=bad, reading=None)
    if offset >= len(rows):
        return out
    r = rows[offset]
    at = r["at"]
    folder = watch.FOLDER.parent / "pressure"
    quality, sid, bounds = _context(folder, at)
    comparisons = rows[offset : offset + limit]
    meta, windows, ecgs = rhythm._history(
        90, margin_ms=180000, focus=(comparisons[-1]["at"] - 300000, at + 300000)
    )
    # Multiple delivered results associated with one capture cannot establish a unique match.
    keys = Counter()
    samples = []
    for item in comparisons:
        q, key, span = _context(folder, item["at"])
        if key:
            keys[key] += 1
        samples.append((item, q, key, span))
    if keys:
        for row in rows[:offset] + rows[offset + limit :]:
            session = _side(folder, "quality", row["at"]).get("session")
            if isinstance(session, str) and re.fullmatch("[0-9a-f]{32}", session):
                key = str(uuid.UUID(session))
                if key in keys:
                    keys[key] += 1
    ambiguous = bool(sid and keys[sid] > 1)
    if ambiguous:
        bounds = None
    a, b = bounds or (at - 60000, at + 60000)
    nearby = [w for w in windows if w["start"] < b and w["end"] >= a]
    out.update(
        reading=dict(
            at=cardiac.stamp(at),
            systolic=r["systolic"],
            diastolic=r["diastolic"],
            pulse=r.get("pulse"),
            irregular=r.get("irregular"),
        ),
        quality=quality,
        timing="user-marked" if bounds else "timestamp only",
        start=cardiac.stamp(a),
        end=cardiac.stamp(b),
        nearby_reports=rhythm._stats(nearby),
        issues=meta["issues"],
        watch_history_from=meta["from_local_date"],
    )
    if ecg_access:
        out["ecg"] = _association(folder, at, ecgs, bounds)
    if ring_access:
        try:
            phone, files, errors = cardiac._cuff_ring_samples(a, b)
            n = (b - a + 999) // 1000
            out["ring"] = dict(
                pulse=ring.metric_summary(phone[1], files[1], 0, n),
                oxygen=ring.metric_summary(phone[0], files[0], 0, n),
                seconds=n,
                unreadable=errors,
            )
        except BAD:
            out["ring"] = {"unavailable": True}
    if imported:
        from . import cuff_csv

        out["continuous_ecg"] = cuff_csv.overlaps(folder.parent, a, b)
    groups = {label: Counter() for label in ("flagged", "unflagged", "unreported")}
    for item, q, key, span in samples:
        group = groups[
            {True: "flagged", False: "unflagged", None: "unreported"}[
                item.get("irregular")
            ]
        ]
        group["readings"] += 1
        if q["movement"] == "flagged" or q["fit"] == "flagged":
            group["quality_warnings"] += 1
        try:
            evidence = (
                {"state": "ambiguous session"}
                if key and keys[key] > 1
                else _evidence(key, span, q, windows)
            )
        except BAD:
            evidence = {"state": "recording unreadable"}
        if item is r:
            out["watch"] = evidence
        if q["placement"] != quality["placement"]:
            group["different_placement"] += 1
        else:
            group[evidence["state"]] += 1
    out["comparison"] = {k: dict(v) for k, v in groups.items()}
    out["compared"] = len(samples)
    return out


def tools(readers, approved=None):
    if not (cardiac.SOURCES["watch"][0] | {"pressure_readings"}) <= readers.keys():
        return ()

    def investigate_cuff_event(offset: int = 0, limit: int = 30) -> dict:
        """Compare one cuff result with permitted sensor evidence and up to 100 readings, newest first.
        Includes unflagged results. Watch history covers 90 days. Nearby data cannot confirm a rhythm."""
        return investigate(
            offset,
            limit=limit,
            ring_access=cardiac.SOURCES["ring"][0] <= readers.keys(),
            ecg_access=approved is None or "ecg_recordings" in approved,
        )

    return (investigate_cuff_event,)
