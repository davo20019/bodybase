"""Explicit local CSV import. Keep untouched voltage and sample times, never infer a time zone."""

import hashlib
import math
import os
import struct
import tempfile
from pathlib import Path
from statistics import median
from pulse_insights.platform_io import is_link, sync_dir

SAMPLE = struct.Struct(">qd")


def ingest(home, stream, paused=lambda: False):
    folder = Path(home) / "pressure" / "continuous"
    if paused() or is_link(folder.parent) or is_link(folder):
        raise ValueError("Unavailable")
    folder.mkdir(parents=True, exist_ok=True, mode=0o700)
    if stream.readline(128).strip().decode("utf-8-sig") != "timestamp_ms,ecg_mv":
        raise ValueError("Expected timestamp_ms,ecg_mv")
    digest = hashlib.sha256()
    count = previous = 0
    f = tempfile.NamedTemporaryFile(dir=folder, suffix=".tmp", delete=False)
    tmp = Path(f.name)
    try:
        with f:
            while line := stream.readline(129):
                if (
                    len(line) > 128
                    or count >= 100_000_000
                    or (count % 65536 == 0 and paused())
                ):
                    raise ValueError("Import interrupted or limit exceeded")
                ts, mv = line.strip().split(b",")
                t, value = int(ts), float(mv)
                if (
                    not ts.isdigit()
                    or not 10**12 <= t < 4 * 10**12
                    or t <= previous
                    or not math.isfinite(value)
                    or abs(value) > 1000
                ):
                    raise ValueError("Invalid or unordered ECG samples")
                previous = t
                row = SAMPLE.pack(t, value)
                digest.update(row)
                f.write(row)
                count += 1
            if count < 2 or paused():
                raise ValueError("Missing samples or history paused")
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, folder / (digest.hexdigest() + ".bin"))
        sync_dir(folder)
    finally:
        # Windows requires the temporary file to be closed even after a failed import.
        tmp.unlink(missing_ok=True)
    return count


def overlaps(home, start, end):
    """Binary search each local file and return a bounded waveform preview with explicit gaps."""
    folder = home / "pressure" / "continuous"
    if is_link(folder.parent) or is_link(folder):
        return []
    found = []
    for path in sorted(folder.glob("*.bin")):
        if is_link(path) or len(found) >= 4:
            continue
        try:
            with path.open("rb") as f:
                lo, hi = 0, os.fstat(f.fileno()).st_size // SAMPLE.size
                while lo < hi:
                    mid = (lo + hi) // 2
                    f.seek(mid * SAMPLE.size)
                    if SAMPLE.unpack(f.read(SAMPLE.size))[0] < start:
                        lo = mid + 1
                    else:
                        hi = mid
                f.seek(lo * SAMPLE.size)
                rows = []
                while data := f.read(SAMPLE.size):
                    t, mv = SAMPLE.unpack(data)
                    if t >= end or len(rows) >= 180000:
                        break
                    if (
                        t < start
                        or (rows and t <= rows[-1][0])
                        or not math.isfinite(mv)
                    ):
                        raise ValueError
                    rows.append((t, mv))
            if len(rows) < 2:
                continue
            gaps = [b[0] - a[0] for a, b in zip(rows, rows[1:])]
            step = median(gaps)
            lost = sum(d for d in gaps if d > step * 2)
            bins = {}
            for t, v in rows:
                bins.setdefault((t - start) * 240 // (end - start), []).append(v)
            found.append(
                dict(
                    first_ms=rows[0][0],
                    last_ms=rows[-1][0],
                    samples=len(rows),
                    median_step_ms=step,
                    gaps=sum(d > step * 2 for d in gaps),
                    observed_ms=rows[-1][0] - rows[0][0] - lost,
                    envelope=[[i, min(v), max(v)] for i, v in bins.items()],
                )
            )
        except (OSError, ValueError, struct.error):
            found.append(dict(unreadable=True))
    return found
