"""Direct Air11 snapshots. Keep the machine time and receipt time distinct."""
import json
import math
from statistics import median
from reading_store import store_reading

SIGNALS = {'PatientFlow': 'Flow', 'MaskPressure': 'Mask pressure', 'Leak': 'Leak',
           '_RR2': 'Breathing rate', '_TD2': 'Tidal volume', '_MV2': 'Minute ventilation',
           'SnoreIndex': 'Snore index', 'FlowLimitation': 'Flow limitation'}
CLOCK = {'device_ms', 'received_ms', 'interval_ms'}


def validate(doc):
    if (not isinstance(doc, dict) or set(doc) != {'kind', 'at', 'test', 'blocks'}
            or doc['kind'] != 'cpap-v1' or type(doc['test']) is not bool
            or type(doc['at']) is not int or not isinstance(doc['blocks'], list)
            or not 1 <= len(doc['blocks']) <= 60):
        raise ValueError
    for block in doc['blocks']:
        if not isinstance(block, dict) or not CLOCK < set(block) <= CLOCK | SIGNALS.keys():
            raise ValueError
        for k in ['received_ms', 'device_ms']:
            if type(block[k]) is not int or not 0 <= block[k] < 4102444800000:
                raise ValueError
        if type(block['interval_ms']) is not int or block['interval_ms'] != 200:
            raise ValueError
        count = None
        for key in set(block) - CLOCK:
            samples = block[key]
            if not isinstance(samples, list) or not 1 <= len(samples) <= 5 or (count and len(samples) != count):
                raise ValueError
            count = len(samples)
            if any(x is not None and (type(x) not in (int, float) or not -1e8 < x < 1e8 or not math.isfinite(x))
                   for x in samples):
                raise ValueError
    if doc['at'] != doc['blocks'][0]['received_ms'] or doc['at'] < 1577836800000:
        raise ValueError


def store(home, doc):
    validate(doc)
    store_reading(home / 'cpap', doc)


# A live upload holds at most 60 one-second packets. The Pixel time is set
# when Bluetooth delivers a block, before queuing it for the Mac. Never use
# file mtimes or network arrival to align delayed uploads.
MARGIN_MS = 120_000


def files(home, start, stop):
    folder = home / 'cpap'
    if folder.is_symlink():
        return
    for f in sorted(folder.glob('*.json')):
        if (f.stem.isdecimal() and len(f.stem) == 13 and not f.is_symlink()
                and start - MARGIN_MS <= int(f.stem) < stop + MARGIN_MS):
            yield f


def _duration(block):
    return len(block[next(iter(block.keys() - CLOCK))]) * block['interval_ms']


def _align(doc, previous):
    """Estimate phone time from block ends. Offset is added to machine time.

    Use one robust anchor per upload. For adjacent batches, gradually apply
    the change from the previous anchor so drift doesn't introduce gaps.
    A discontinuity or a different capture mode starts a fresh estimate.
    """
    blocks = doc['blocks']
    starts = [b['device_ms'] for b in blocks]
    ends = [b['device_ms'] + _duration(b) for b in blocks]
    offsets = [b['received_ms'] - end for b, end in zip(blocks, ends)]
    offset = round(median(offsets))
    residuals = [abs(v - offset) for v in offsets]
    gaps = sum(abs(a - b) > 100 for a, b in zip(starts[1:], ends))
    # A single delayed Bluetooth callback should not shift an entire batch.
    # With conflicting anchors, preserve the recording but exclude it from joins.
    warning = (any(a < b for a, b in zip(starts[1:], ends))
               or sum(r > 500 for r in residuals) * 4 > len(blocks))
    initial = offset
    if previous and doc['test'] == previous['test']:
        gap = starts[0] - previous['device_end_ms']
        phone_gap = blocks[0]['received_ms'] - _duration(blocks[0]) - previous['receipt_end_ms']
        if abs(phone_gap) < 25_000:
            if abs(gap) > 100:
                gaps += 1
            elif not previous['clock_warning']:
                change = abs(offset - previous['correction_ms'])
                if change <= 500:
                    initial = previous['correction_ms']
                elif change > 2000:
                    warning = True

    span = ends[-1] - starts[0]

    def corrected(t):
        if warning:
            return None
        return t + initial + round((offset - initial) * (t - starts[0]) / span)

    aligned = [dict(b, corrected_ms=corrected(start), corrected_end_ms=corrected(end))
               for b, start, end in zip(blocks, starts, ends)]
    return dict(test=doc['test'], at=doc['at'], blocks=aligned,
                corrected_ms=corrected(starts[0]), corrected_end_ms=corrected(ends[-1]),
                device_end_ms=ends[-1], receipt_end_ms=blocks[-1]['received_ms'],
                correction_ms=None if warning else offset, clock_warning=warning, gaps=gaps)


def aligned_batches(paths):
    """Yield corrected views without modifying the original records."""
    previous = None
    for f in paths:
        try:
            doc = json.loads(f.read_bytes())
            validate(doc)
            if str(doc['at']) != f.stem:
                continue
        except (ValueError, OSError, TypeError):
            continue
        previous = _align(doc, previous)
        yield previous


def recent(home, limit=12):
    """Journal summaries. Checks stay separate from live recordings."""
    if limit < 1:
        return []
    paths = list(files(home, 0, 4102444800000))[-(limit + 1):]
    result = []
    for batch in aligned_batches(paths):
        blocks = batch.pop('blocks')
        present = {k for b in blocks for k in SIGNALS.keys() & b.keys() if any(v is not None for v in b[k])}
        result.append(dict(batch, packets=len(blocks),
                           signals=[v for k, v in SIGNALS.items() if k in present]))
    return result[::-1][:limit]


def samples(home, start, stop):
    """Yield live sample times in Pixel epoch ms, preserving nulls and gaps."""
    for batch in aligned_batches(files(home, start, stop)):
        if batch['test'] or batch['clock_warning']:
            continue
        for b in batch['blocks']:
            a, end = b['corrected_ms'], b['corrected_end_ms']
            if end <= start or a >= stop:
                continue
            keys = SIGNALS.keys() & b.keys()
            count = len(b[next(iter(keys))])
            for i in range(count):
                at = a + round(i * (end - a) / count)
                if start <= at < stop:
                    yield at, {k: b[k][i] for k in keys}


def timeline(home, start, stop):
    """Minute medians in the same bins as pulse, sound and oxygen."""
    from collections import defaultdict
    rows = defaultdict(list)
    for at, values in samples(home, start, stop):
        minute = (at - start) // 60_000
        for key in ('_RR2', 'Leak', '_MV2', '_TD2'):
            value = values.get(key)
            if value is not None:
                rows[minute, key].append(value)
    series = defaultdict(list)
    for (minute, key), values in sorted(rows.items()):
        a = minute * 60_000
        series[key].append([a, min(stop - start, a + 60_000), round(median(values), 3)])
    return dict(series)
