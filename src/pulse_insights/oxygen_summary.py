"""Shared oxygen reporting. All times are milliseconds, with half-open windows."""
from bisect import bisect_left
import json
from statistics import mean

from . import MINUTE, merge


def series_rows(home):
    """A newer overlapping import replaces the interval at the same timestamp."""
    rows = {}
    for path in sorted((home / 'health').glob('*-oxygen-series.json')):
        for row in json.loads(path.read_bytes())['records']:
            rows[row[0]] = row
    return sorted(rows.values())


def summary_markers(times, blocks):
    """A lone value at the start of a sleep block may be a sleep summary."""
    flags = set()
    for a, b in merge(blocks):
        i = bisect_left(times, a)
        if b-a >= 10*MINUTE and i < len(times) and times[i] == a and bisect_left(times, b) == i+1:
            flags.add(a)
    return flags


def summarize(start, end, stages, points, series):
    """Use the full staged window, including awakenings, or the recording if unstaged."""
    blocks = merge(stages)
    window = [(max(start, a), min(end, b)) for a,b in blocks if b > start and a < end]
    if window:
        start, end = window[0][0], window[-1][1]
    span = end-start
    flags = summary_markers(sorted(points), blocks)
    samples = sorted((t, v) for t,v in points.items() if start <= t < end and t not in flags and 0 < v <= 100)
    values = [v for _,v in samples]
    individual = dict(count=len(values), possible_summary_count=sum(start <= t < end for t in flags),
                      sampled_minutes=len({(t-start)//MINUTE for t,_ in samples}),
                      average_pct=round(mean(values), 2) if values else None,
                      minimum_pct=min(values, default=None), maximum_pct=max(values, default=None))

    rows = [r for r in series if r[0] < end and r[1] > start and r[0] < r[1] and 0 < r[2] <= 100]
    # Boundary intervals contribute only their overlap to coverage. Their means
    # and extrema may represent time outside the window, so leave those out.
    covered = merge((max(start, a), min(end, b)) for a,b,*_ in rows)
    duration = sum(b-a for a,b in covered)
    gaps = [b-a for a,b in zip([start]+[b for _,b in covered], [a for a,_ in covered]+[end]) if b > a]
    whole = [r for r in rows if start <= r[0] and r[1] <= end]
    weight = sum(b-a for a,b,*_ in whole)
    overlap = weight > sum(b-a for a,b in merge(r[:2] for r in whole))
    avg = None
    if weight and not overlap:
        avg = round(sum((b-a)*v for a,b,v,*_ in whole)/weight, 2)
    lows = [r[3] for r in whole if r[3] is not None]
    highs = [r[4] for r in whole if r[4] is not None]
    intervals = dict(count=len(rows), whole_count=len(whole), overlapping=overlap,
                     covered_min=round(duration/MINUTE, 2),
                     coverage_pct=round(100*duration/span, 2) if span > 0 else None,
                     gap_count=len(gaps), gap_min=round(sum(gaps)/MINUTE, 2),
                     longest_gap_min=round(max(gaps, default=0)/MINUTE, 2),
                     average_pct=avg, minimum_pct=min(lows, default=None), maximum_pct=max(highs, default=None),
                     minimum_count=len(lows), maximum_count=len(highs))
    return dict(window='sleep stages' if window else 'recording', window_min=round(span/MINUTE, 2),
                individual=individual, intervals=intervals), samples
