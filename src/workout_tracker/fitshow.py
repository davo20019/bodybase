"""Step counter from FitShow treadmill status frames (vendor characteristic FFF1).

Worked out from recordings, not from a published spec. The counter behaves like
steps but has not been confirmed against a real count, so treat it as a guess.
"""
from functools import reduce

RUNNING = (0x03, 0x04)  # moving, slowing down


def steps(data):
    b = bytes(data)
    if len(b) != 17 or b[0] != 0x02 or b[1] != 0x51 or b[-1] != 0x03 or b[2] not in RUNNING:
        return None
    if reduce(lambda a, x: a ^ x, b[1:-2]) != b[-2]:
        return None
    return int.from_bytes(b[11:13], "little")
