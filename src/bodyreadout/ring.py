"""Reads recordings saved by a Wellue O2Ring-S finger oximeter. Files only: nothing here talks to the ring.

File: 10-byte header, then 3 bytes a second (oxygen %, pulse, flags), then a 48-byte summary written by the ring.
Format published by the o2ring-s-protocol project (MIT): https://github.com/nglessner/o2ring-s-protocol
Files are named by start time, on the ring's own clock: YYYYMMDDHHMMSS.bin
"""
import re
from datetime import datetime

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
    rows = []
    for i in range(0, len(body), 3):
        oxygen, pulse, flags = body[i:i + 3]
        good = flags == 0
        rows.append((oxygen if good and 50 <= oxygen <= 100 else None, pulse if good and 25 <= pulse <= 220 else None))
    return {"start": datetime.strptime(stamp[1], "%Y%m%d%H%M%S").timestamp(), "rows": rows,
            "ring_summary": {"average": trailer[34], "lowest": trailer[35], "drops_3_points": trailer[36], "drops_4_points": trailer[37],
                             "seconds_below_90": int.from_bytes(trailer[39:41], "little")}}


def recordings(folder):
    """(readable recordings, problems). One bad file never hides the others."""
    good, bad = [], []
    for path in sorted(folder.glob("*.bin")) if folder.is_dir() else ():
        try:
            good.append(parse(path.read_bytes(), path.name))
        except (OSError, ValueError) as e:
            bad.append(f"{path.name}: {e}")
    return good, bad
