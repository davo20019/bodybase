"""Reads recordings saved by a Wellue O2Ring-S finger oximeter. Files only: nothing here talks to the ring.

File: 10-byte header, then 3 bytes a second (oxygen %, pulse, motion/reminders), then a 48-byte summary written by the ring.
Format published by the o2ring-s-protocol project (MIT): https://github.com/nglessner/o2ring-s-protocol
Files are named by start time, on the ring's own clock: YYYYMMDDHHMMSS.bin
"""
import json
import re
from datetime import datetime, timedelta

from pulse_insights.platform_io import is_link

HEADER, TRAILER, MARK = 10, 48, bytes.fromhex("48125ada")


def parse(blob, name):
    """Start time, one (oxygen, pulse) per second with None where the ring had no good reading, and its own summary."""
    stamp = re.match(r"(\d{14})", name)
    if not stamp:
        raise ValueError("The file name has no start time.")
    body, trailer = blob[HEADER:-TRAILER], blob[-TRAILER:]
    if len(blob) < HEADER + TRAILER + 3 or blob[:2] != b"\x01\x03":
        raise ValueError("Not an O2Ring-S recording.")
    if trailer[4:8] != MARK:
        raise ValueError("The ring had not finished this recording. Download it again.")
    if len(body) % 3 or int.from_bytes(trailer[12:14], "little") != (len(body) // 3) & 0xFFFF:
        raise ValueError("This recording is incomplete.")
    # Keep the original bytes. "rows" remains the strict, historically comparable
    # series used by the watch joins, coverage checks and cuff reports.
    rows = []
    for i in range(0, len(body), 3):
        oxygen, pulse, flags = body[i:i + 3]
        good = flags == 0
        rows.append((oxygen if good and 50 <= oxygen <= 100 else None, pulse if good and 25 <= pulse <= 220 else None))
    return {"id": stamp[1], "start": datetime.strptime(stamp[1], "%Y%m%d%H%M%S").timestamp(),
            "rows": rows, "flags": list(body[2::3]), "oxygen": body[::3], "pulse": body[1::3],
            "ring_summary": {"average": trailer[34], "lowest": trailer[35], "drops_3_points": trailer[36], "drops_4_points": trailer[37],
                             "seconds_below_90": int.from_bytes(trailer[39:41], "little")}}


def local(t):
    return datetime.fromtimestamp(t).astimezone().isoformat(timespec="seconds")


def night_of(start):
    # Same local noon boundary as the watch reports, including across DST changes.
    return (datetime.fromtimestamp(start) - timedelta(hours=12)).date().isoformat()


def read(folder, recording_id):
    if not isinstance(recording_id, str) or not re.fullmatch(r"[0-9]{14}", recording_id):
        raise ValueError("Use the recording id from ring_recordings.")
    path = folder / (recording_id + ".bin")
    try:
        if is_link(folder) or is_link(path) or not path.is_file() or path.stat().st_size > 1024 * 1024:
            raise ValueError("Recording unavailable.")
        record = parse(path.read_bytes(), path.name)
        local(record["start"] + len(record["rows"]))
        return record
    except (OSError, OverflowError) as e:
        raise ValueError("Recording unavailable.") from e


def files(folder):
    if not folder.is_dir() or is_link(folder):
        return []
    return sorted(folder.glob("*.bin"), reverse=True)


def recordings(folder, paths=None):
    """Read only the requested sessions. A damaged file never hides the others."""
    good, bad = [], []
    for path in reversed(files(folder)) if paths is None else paths:
        try:
            good.append(read(folder, path.stem))
        except ValueError as e:
            bad.append(f"{path.name}: {e}")
    return good, bad


# Phone receipt times are independent of the device clock. These snapshots live
# inside the existing private health archive, outside the completed .bin index.
BLOCK_MS = 300_000


def phone_block(home, start):
    folder = home / "health" / "ring-live"
    path = folder / f"{start}.json"
    if is_link(folder.parent) or is_link(folder) or is_link(path):
        raise ValueError("Linked ring history")
    if not path.exists():
        return []
    if path.stat().st_size > 1024 * 1024:
        raise ValueError("Oversized ring snapshot")
    doc = json.loads(path.read_bytes())
    if not isinstance(doc, dict) or doc.get("kind") != "o2ring-live-v1" or doc.get("start") != start:
        raise ValueError("Unknown ring snapshot")
    rows = doc.get("records")
    if not isinstance(rows, list) or not rows:
        raise ValueError("Missing samples")
    previous = start - 1
    for row in rows:
        if (not isinstance(row, list) or len(row) != 3 or type(row[0]) is not int
                or not previous < row[0] < start + BLOCK_MS or not valid_pair(*row[1:])):
            raise ValueError("Invalid ring sample")
        previous = row[0]
    if doc.get("end") != previous + 1:
        raise ValueError("Invalid snapshot end")
    return rows


def valid_pair(oxygen, pulse):
    return ((oxygen is not None or pulse is not None)
            and (oxygen is None or type(oxygen) is int and 50 <= oxygen <= 100)
            and (pulse is None or type(pulse) is int and 25 <= pulse <= 220))


def sample_summary(samples):
    oxygen = [o for o, _ in samples if o is not None]
    pulse = [p for _, p in samples if p is not None]
    return dict(usable=len(oxygen), average=round(sum(oxygen) / len(oxygen), 1) if oxygen else None,
                lowest=min(oxygen, default=None), pulse=round(sum(pulse) / len(pulse)) if pulse else None)


def phone_window(home, start, end):
    """Read saved Bluetooth samples for a half-open phone-clock interval."""
    if not 0 < end - start <= 26 * 3600000:
        raise ValueError("Choose one day or less")
    selected, damaged = [], 0
    for block in range(start - start % BLOCK_MS, end, BLOCK_MS):
        try:
            rows = phone_block(home, block)
        except (OSError, ValueError, RecursionError):
            damaged += 1
            continue
        selected.extend(row for row in rows if start <= row[0] < end)
    return selected, damaged


def candidates(folder, start, end):
    """Skip recordings that cannot intersect this millisecond window, including overnight files."""
    for path in files(folder):
        try:
            at = datetime.strptime(path.stem, "%Y%m%d%H%M%S").timestamp()*1000
        except (ValueError, OverflowError, OSError):
            continue
        # The receiver accepts at most 1 MiB, with three bytes per second.
        if at < end and at + (1024**2 // 3)*1000 > start:
            yield path


def recorded_window(home, start, end):
    """Validated file values keyed by second. Conflicting file values stay unknown."""
    saved = {}
    damaged = 0
    conflicts = set()
    for path in candidates(home / "ring", start, end):
        try:
            wall = datetime.strptime(path.stem, "%Y%m%d%H%M%S")
            # A local filename has no UTC offset. Do not pick a side of a repeated
            # or nonexistent hour when assigning it to the phone timeline.
            if wall.timestamp() != wall.replace(fold=1).timestamp():
                raise ValueError("Ambiguous ring clock")
            record = read(path.parent, path.stem)
        except (ValueError, OSError, OverflowError):
            damaged += 1
            continue
        first = round(record["start"] * 1000)
        begin = max(0, (start-first+999)//1000)
        stop = min(len(record["rows"]), (end-first+999)//1000)
        for i in range(begin, stop):
            pair = record["rows"][i]
            if pair == (None, None):
                continue
            second = (first + 1000*i - start) // 1000
            previous = saved.get(second)
            if previous is None or previous == pair:
                saved[second] = pair
                continue
            merged = []
            for column, (old, new) in enumerate(zip(previous, pair)):
                if old is not None and new is not None and old != new:
                    conflicts.add((second, column))
                merged.append(None if (second, column) in conflicts else old if old is not None else new)
            saved[second] = tuple(merged)
    return saved, damaged, len(conflicts)


def second_metrics(rows, recorded, start, begin, stop):
    """Prefer phone values independently for oxygen and pulse. Limit work to one hour at a time."""
    phone = ({}, {})
    fallback = ({}, {})
    for at, oxygen, pulse in rows:
        second = (at - start) // 1000
        for column, value in zip(phone, (oxygen, pulse)):
            if value is not None:
                column.setdefault(second, []).append(value)
    for second in range(begin, stop):
        pair = recorded.get(second)
        if pair is None:
            continue
        for live, saved, value in zip(phone, fallback, pair):
            if value is not None and second not in live:
                saved[second] = [value]
    return phone, fallback


def metric_summary(phone, fallback, begin, seconds):
    """Each observed second has equal weight, even with several Bluetooth replies."""
    values, means = [], []
    phone_count = 0
    for second in range(begin, begin + seconds):
        samples = phone.get(second) or fallback.get(second)
        if samples:
            phone_count += int(second in phone)
            values.extend(samples)
            means.append(sum(samples) / len(samples))
    return dict(seconds=len(means), phone_seconds=phone_count, file_seconds=len(means)-phone_count,
                average=round(sum(means) / len(means), 1) if means else None,
                low=min(values, default=None), high=max(values, default=None))


def phone_hours(home, start, end):
    """Reconcile on read. Neither source is modified, including when a late file arrives."""
    rows, damaged = phone_window(home, start, end)
    recorded, bad, conflicts = recorded_window(home, start, end)
    result = []
    pos = 0
    for hour in range(start, end, 3600000):
        begin = (hour-start)//1000
        stop = min(begin+3600, (end-start+999)//1000)
        first = pos
        while pos < len(rows) and rows[pos][0] < hour + 3600000:
            pos += 1
        part = rows[first:pos]
        phone, fallback = second_metrics(part, recorded, start, begin, stop)
        live = phone[0].keys() | phone[1].keys()
        added = fallback[0].keys() | fallback[1].keys()
        covered = live | added
        if not covered:
            continue
        oxygen, pulse = [metric_summary(p, f, begin, stop-begin) for p, f in zip(phone, fallback)]
        times = [at for at, _, _ in part]
        times.extend(start + sec*1000 for sec in added)
        result.append(dict(hour=hour, first=min(times), last=max(times), count=len(covered),
                           phone_seconds=len(live), recovered_seconds=len(added-live),
                           supplemented_seconds=len(added & live), usable=oxygen["seconds"],
                           average=oxygen["average"], lowest=oxygen["low"], pulse=pulse["average"]))
    return dict(hours=result[::-1], damaged=damaged+bad, conflicts=conflicts)


def coverage(home, start, end):
    """Count missing phone seconds and the ones supplied by completed files. No sensor values."""
    if start % 1000 or end % 1000:
        raise ValueError("Choose whole seconds.")
    rows, damaged = phone_window(home, start, end)
    recorded, bad, conflicts = recorded_window(home, start, end)
    seconds = (end-start)//1000
    # A phone second counts once, even with multiple replies or just one valid metric.
    live = {(at-start)//1000 for at, _, _ in rows}
    gaps = []
    missing = recovered = both = 0
    for second in range(seconds):
        if second in live:
            continue
        if second == 0 or second-1 in live:
            gaps.append(dict(start=local(start//1000+second), seconds=0, recovered_seconds=0,
                             both_metrics_recovered_seconds=0))
        gap = gaps[-1]
        missing += 1
        gap["seconds"] += 1
        pair = recorded.get(second, (None, None))
        if pair != (None, None):
            recovered += 1
            gap["recovered_seconds"] += 1
            if None not in pair:
                both += 1
                gap["both_metrics_recovered_seconds"] += 1
    return dict(start=local(start//1000), end_exclusive=local(end//1000), seconds=seconds,
                phone_seconds=len(live), phone_gap_seconds=missing, recovered_seconds=recovered,
                both_metrics_recovered_seconds=both, still_missing_seconds=missing-recovered,
                gap_count=len(gaps), gaps=gaps[:100], gaps_truncated=len(gaps)>100,
                unreadable_files=damaged+bad, conflicting_values=conflicts)


# Verified against Lepu OxyII OxyFile 1.4.3, with all 256 byte values.
# A reminder is an alert marker. It says nothing about contact.
def markers(byte):
    return dict(motion=(byte & 63) * 2, pulse_reminder=bool(byte & 64),
                oxygen_reminder=bool(byte & 128))


def reason(oxygen, byte):
    if not 50 <= oxygen <= 100:
        return "outside_analysis_range"
    if byte & 63:
        return "motion_and_reminder" if byte & 192 else "motion"
    return "reminder_only" if byte else "included"


def metrics(record, strict):
    values = record["oxygen"]
    flags = record["flags"]
    usable = [v for i, v in enumerate(values) if 50 <= v <= 100 and (not strict or not flags[i])]
    low = min(usable, default=None)
    first = next((i for i, v in enumerate(values) if v == low and (not strict or not flags[i])), None)
    return dict(usable_seconds=len(usable), average=round(sum(usable)/len(usable), 1) if usable else None,
                lowest=low, lowest_at=local(record["start"] + first) if first is not None else None,
                seconds_below_90=sum(v < 90 for v in usable) if usable else None)


def reconcile(record, full, strict):
    """Account for the strict filter independently of any firmware remainder."""
    device = record["ring_summary"]
    excluded = dict(motion=0, reminder_only=0, motion_and_reminder=0)
    matches = []
    count = 0
    for i, (v, byte) in enumerate(zip(record["oxygen"], record["flags"])):
        if 50 <= v < 90 and byte:
            excluded[reason(v, byte)] += 1
        if 50 <= v <= 100 and v == device["lowest"]:
            count += 1
            if len(matches) < 12:
                matches.append(dict(at=local(record["start"] + i), strict_status=reason(v, byte)))
    delta = device["seconds_below_90"] - full["seconds_below_90"] if full["usable_seconds"] else None
    agrees = delta == 0 and full["lowest"] == device["lowest"]
    removed = sum(excluded.values())
    message = (f"Device and in-range samples agree. Strict filter excluded {removed} low seconds."
               if agrees else "Device and in-range samples differ or cannot be compared. Cause unresolved.")
    return dict(device_matches_samples=agrees, device_minus_unfiltered_seconds=delta,
                excluded_low_seconds=removed, excluded_low_by_reason=excluded,
                outside_range_seconds=len(record["rows"])-full["usable_seconds"],
                marked_in_range_seconds=full["usable_seconds"]-strict["usable_seconds"],
                device_minimum_matches=matches, device_minimum_match_count=count,
                matches_truncated=count > len(matches), explanation=message)


def describe(record):
    strict = metrics(record, True)
    full = metrics(record, False)
    return dict(id=record["id"], started=local(record["start"]),
                end_exclusive=local(record["start"] + len(record["rows"])),
                night_of=night_of(record["start"]), seconds=len(record["rows"]),
                usable_pulse_seconds=sum(p is not None for _, p in record["rows"]),
                **strict, ring_summary=record["ring_summary"], unfiltered=full, filtered=strict,
                reconciliation=reconcile(record, full, strict))


def listing(folder, limit, offset):
    if type(limit) is not int or type(offset) is not int or limit < 1 or offset < 0:
        raise ValueError("Use a positive limit and a nonnegative offset.")
    paths = files(folder)
    stop = offset + min(limit, 100)
    results, problems = [], []
    for path in paths[offset:stop]:
        try:
            results.append(describe(read(folder, path.stem)))
        except ValueError as e:
            problems.append(f"{path.name}: {e}")
    return dict(recordings=results, problems=problems, next_offset=stop if stop < len(paths) else None)


def raw(folder, recording_id, start_second, seconds):
    if type(start_second) is not int or type(seconds) is not int or start_second < 0 or seconds < 1:
        raise ValueError("Use a nonnegative start_second and a positive number of seconds.")
    r = read(folder, recording_id)
    size = len(r["rows"])
    stop = min(size, start_second + min(seconds, 600))
    rows = []
    for i in range(start_second, stop):
        oxygen, pulse = r["rows"][i]
        rows.append(dict(second=i, at=local(r["start"] + i), spo2_pct=oxygen, pulse_bpm=pulse, flags=r["flags"][i],
                         raw_oxygen_byte=r["oxygen"][i], raw_pulse_byte=r["pulse"][i],
                         strict_status=reason(r["oxygen"][i], r["flags"][i]), **markers(r["flags"][i])))
    return dict(recording_id=r["id"], started=local(r["start"]), total_seconds=size, rows=rows,
                next_second=stop if stop < size else None,
                quality="Original bytes can include sentinels. Strict fields exclude motion, reminders and out-of-range values.")
