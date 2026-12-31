"""Phone sensor recordings. The format describes signals, independent of BLE vendor.

Java EcgRecording writes a big-endian header followed by complete packets.
Version 1 has ECG only. Version 2 also allows RR batches and RR-only sessions.
All offsets count actual samples/intervals, never synthesized wall-clock time.
"""
from datetime import datetime, timezone
import os
import re
import struct

from pulse_insights.platform_io import is_link, open_binary

ID = re.compile(r"[0-9]{13}[.](?:ecg|rr)")
FRAME = struct.Struct(">qq")
BATCH = struct.Struct(">hq")
COUNT = struct.Struct(">h")
PAGE = 10


def _folder():
    from phone_host import root
    folder = root.parent / "chest-ecg"
    if is_link(folder):
        raise ValueError
    return folder


def _exact(f, size):
    data = f.read(size)
    if len(data) != size:
        raise EOFError
    return data


def _read(recording_id, signal=None, offset=0, limit=0):
    if not ID.fullmatch(recording_id) or offset < 0:
        raise ValueError
    path = _folder() / recording_id
    if not path.is_file():
        raise ValueError
    with open_binary(path, buffering=65536) as f:
        # Snapshot length so ongoing recording never extends this request.
        end = os.fstat(f.fileno()).st_size
        magic, size = struct.unpack(">IH", _exact(f, 6))
        if magic not in (0x45434701, 0x45434702) or not 1 <= size <= 64:
            raise ValueError
        model = _exact(f, size).decode("ascii")
        hz, start = struct.unpack(">iq", _exact(f, 12))
        if (not 0 <= hz <= 4096 or (hz == 0) != recording_id.endswith(".rr")
                or start != int(path.stem) or not model.isprintable()):
            raise ValueError
        info = dict(recording_id=recording_id, source=model, started_ms=start,
                    started_utc=datetime.fromtimestamp(start/1000, timezone.utc).isoformat(),
                    capture="workout" if not hz else "chest", ecg_hz=hz or None)
        samples = beats = gaps = segment = 0
        finished = partial = False
        last = previous_rr = None
        rows = []
        while f.tell() < end:
            try:
                count, = COUNT.unpack(_exact(f, 2))
                if count == 0:
                    finished = True
                    break
                if count == -32768 and magic == 0x45434702:
                    count, at = BATCH.unpack(_exact(f, BATCH.size))
                    n = abs(count)
                    if not 1 <= n <= 256:
                        raise ValueError
                    data = _exact(f, n*2)
                    if f.tell() > end:
                        raise EOFError
                    if count < 0 or previous_rr is None or not 0 <= at-previous_rr <= 5000:
                        segment += 1
                    previous_rr = at
                    if signal == "rr" and beats+n > offset and beats < offset+limit:
                        left, right = max(0, offset-beats), min(n, offset+limit-beats)
                        ticks = struct.unpack(f">{n}H", data)[left:right]
                        rows.append(dict(offset=beats+left, received_ms=at, segment=segment,
                                         ticks_1024=list(ticks), rr_ms=[round(v*1000/1024, 3) for v in ticks]))
                    beats += n
                else:
                    n = abs(count)
                    if n > 4096 or not hz:
                        raise ValueError
                    ns, at = FRAME.unpack(_exact(f, FRAME.size))
                    data = _exact(f, n*4)
                    if f.tell() > end:
                        raise EOFError
                    if count < 0:
                        gaps += 1
                    if signal == "ecg" and samples+n > offset and samples < offset+limit:
                        left, right = max(0, offset-samples), min(n, offset+limit-samples)
                        if not rows or rows[-1]["segment"] != gaps:
                            rows.append(dict(offset=samples+left, segment=gaps, microvolts=[],
                                             first_frame_received_ms=at, frame_end_offset=samples+n-1,
                                             frame_end_device_ns=str(ns)))
                        rows[-1]["microvolts"].extend(struct.unpack(f">{n}i", data)[left:right])
                    samples += n
                last = at
            except EOFError:
                partial = True
                break
        info.update(ecg_samples=samples, ecg_gaps=gaps, rr_intervals=beats, rr_segments=segment,
                    last_packet_ms=last, finished=finished, incomplete_packet=partial,
                    signals=[k for k,v in (("ecg",samples),("rr",beats)) if v])
        if signal:
            total = samples if signal == "ecg" else beats
            info.update(signal=signal, offset=offset, data=rows,
                        next_offset=offset+limit if offset+limit < total else None)
        return info


def sensor_recordings(offset: int = 0) -> dict:
    """List chest ECG and Bluetooth RR recordings including Polar H10, newest first, 10 per page.
    Use recording_id with sensor_ecg or sensor_rr. Separate workout and chest recordings can
    overlap. Do not double count. Unfinished can mean active or interrupted. No diagnosis."""
    if offset < 0:
        raise ValueError
    folder = _folder()
    ids = sorted((p.name for p in folder.iterdir() if ID.fullmatch(p.name) and not is_link(p) and p.is_file()),
                 reverse=True) if folder.exists() else []
    rows = []
    for key in ids[offset:offset+PAGE]:
        try:
            rows.append(_read(key))
        except (OSError, ValueError, EOFError):
            rows.append(dict(recording_id=key, unavailable=True))
    return dict(recordings=rows, total=len(ids), next_offset=offset+PAGE if offset+PAGE < len(ids) else None)


def sensor_ecg(recording_id: str, offset: int = 0, limit: int = 2600) -> dict:
    """Raw ECG in microvolts by sample offset (limit 1–3900). Get IDs from sensor_recordings.
    Use ecg_hz, keep segments separate across gaps. Device nanoseconds refer to the original
    frame end on a relative clock. Phone receipt times are Unix ms. No rhythm classification."""
    if not 1 <= limit <= 3900:
        raise ValueError
    return _read(recording_id, "ecg", offset, limit)


def sensor_rr(recording_id: str, offset: int = 0, limit: int = 120) -> dict:
    """Measured Bluetooth RR intervals by interval offset (limit 1–300), oldest first.
    Get IDs from sensor_recordings. Raw 1/1024 s ticks and milliseconds. Phone receipt time is
    per packet, not a beat timestamp. Separate segments at gaps. Missing beats are possible.
    Older ECG-only sessions have no measured RR. Never infer RR from workout BPM."""
    if not 1 <= limit <= 300:
        raise ValueError
    return _read(recording_id, "rr", offset, limit)


READERS = (sensor_recordings, sensor_ecg, sensor_rr)
