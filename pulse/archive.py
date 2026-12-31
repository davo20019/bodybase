"""Private, append-only gzip chunks. Ack only after durable storage."""
from pulse_insights.platform_io import sync_dir
import gzip
import json
import os
from pathlib import Path
import tempfile
import uuid
import zlib


def decode(blob):
    d = zlib.decompressobj(16 + zlib.MAX_WBITS)
    raw = d.decompress(blob, 1_000_000)
    if not d.eof or d.unused_data or d.unconsumed_tail:
        raise ValueError("Invalid compressed record")
    line, body = raw.split(b'\n',1)
    meta = json.loads(line)
    if (meta.get('format') != 1 or str(uuid.UUID(meta['session'])) != meta['session']
            or type(meta['part']) is not int or not 0 <= meta['part'] <= 9999999
            or meta['mode'] not in ('night','workout','research') or type(meta['epoch_ms']) is not int
            or not isinstance(meta['sensors'],list)):
        raise ValueError('Bad metadata')
    return meta,body


def store(base,blob):
    """Return the metadata of a newly committed batch, or None for a replay."""
    meta,_ = decode(blob)
    folder = base / 'sessions' / meta['session']
    folder.mkdir(parents=True,exist_ok=True,mode=0o700)
    dst = folder / f"{meta['part']:07d}.gz"
    if dst.exists():
        if dst.read_bytes()!=blob:
            raise ValueError('Conflicting batch')
        return
    with tempfile.NamedTemporaryFile(dir=folder, delete=False) as f:
        f.write(blob)
        f.flush()
        os.fsync(f.fileno())
    try:
        os.replace(f.name,dst)
        sync_dir(folder)
    finally:
        Path(f.name).unlink(missing_ok=True)
    return meta


def parts(folder):
    for path in sorted(folder.glob('*.gz')):
        yield decode(path.read_bytes())


def expand_compact(blob):
    """Expand a negotiated BRN1 night part for the existing text archive."""
    import struct

    meta, body = decode(blob)
    if meta['mode'] != 'night' or len(body) < 9 or not body.startswith(b'BRN1'):
        raise ValueError('Invalid compact night header')
    length, count = struct.unpack_from('>IB', body, 4)
    pos = 9 + length
    if pos > len(body):
        raise ValueError('Invalid night row length')
    streams = {}
    for _ in range(count):
        if pos + 6 > len(body):
            raise ValueError('Missing night column')
        index, width, n = struct.unpack_from('>BBI', body, pos)
        pos += 6
        if (index in streams or index >= len(meta['sensors']) or
                width < 12 or width % 4 or not n or n * width > len(body) - pos):
            raise ValueError('Invalid night column')
        rows = bytearray(n * width)
        for k in range(width):
            rows[k::width] = body[pos:pos+n]
            pos += n
        streams[index] = [struct.iter_unpack('>qi' + 'f' * (width // 4 - 3), rows), 0]
    if pos != len(body):
        raise ValueError('Trailing night columns')

    # Nine significant digits round-trip binary32, including subnormal fields.
    # Keep nanosecond timestamps and accuracy as integers, even out of order.
    raw = bytearray(json.dumps(meta, ensure_ascii=False, separators=(',', ':')).encode() + b'\n')
    script = body[9:9+length]
    pos = 0
    while pos < length:
        end = script.find(b'\0', pos)
        if end == -1:
            raw.extend(script[pos:])
            break
        raw.extend(script[pos:end])
        if end+1 == length or script[end+1] not in streams:
            raise ValueError('Unknown night stream')
        index = script[end+1]
        state = streams[index]
        event = next(state[0], None)
        if event is None:
            raise ValueError('Missing night row')
        delta, accuracy, *values = event
        state[1] += delta
        if not -(1<<63) <= state[1] < 1<<63:
            raise ValueError('Invalid night timestamp')
        raw.extend(f'{state[1]} {index} {accuracy}'.encode('ascii'))
        for value in values:
            raw.extend(f' {value:.9g}'.encode('ascii'))
        raw.append(10)
        if len(raw) >= 1_000_000:
            raise ValueError('Oversized night part')
        pos = end + 2
    if len(raw) >= 1_000_000 or any(next(it, None) is not None for it, _ in streams.values()):
        raise ValueError('Inconsistent night part')
    return gzip.compress(raw, compresslevel=6, mtime=0)


def store_compact(base, blob):
    expanded = expand_compact(blob)
    try:
        return store(base, expanded)
    except ValueError:
        # A legacy upload may already have committed before a lost receipt
        # and receiver upgrade. Never overwrite it. Compare only the Android
        # float fields by binary32 value. SDK and diagnostic rows stay exact.
        meta, rows = decode(expanded)
        path = base / 'sessions' / meta['session'] / f"{meta['part']:07d}.gz"
        if not path.is_file():
            raise
        prior, body = decode(path.read_bytes())
        if prior != meta or not _same_night_rows(meta, rows, body):
            raise
        sync_dir(path.parent)
        return None


def _same_night_rows(meta, left, right):
    import struct

    def bits(values):
        return [struct.pack('>f', float(v)) for v in values]

    if left.count(b'\n') != right.count(b'\n') or not left.endswith(b'\n') or not right.endswith(b'\n'):
        return False
    for a, b in zip(left.split(b'\n'), right.split(b'\n')):
        if a == b:
            continue
        x, y = a.split(), b.split()
        if len(x) < 4 or len(x) != len(y) or x[:3] != y[:3]:
            return False
        i = int(x[1])
        if not 0 <= i < len(meta['sensors']):
            return False
        sensor = meta['sensors'][i]
        if not isinstance(sensor, dict) or str(sensor.get('type', '')).startswith('samsung.sdk.'):
            return False
        try:
            if bits(x[3:]) != bits(y[3:]):
                return False
        except (OverflowError, ValueError, struct.error):
            return False
    return True
