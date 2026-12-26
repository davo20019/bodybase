import struct
from functools import reduce
from operator import xor

import pytest

from workout_tracker.ble import BIKE_DATA, TREADMILL_DATA, FITSHOW_STATUS, RENPHO_STATUS, Parser
from workout_tracker.config import Machine
from workout_tracker.store import Store

T0 = 1_700_000_000
BIKE = Machine("bike", "TEST-BIKE", 0.5)
TREADMILL = Machine("treadmill", "TEST-TREADMILL")


def bike_frame(distance, calories, watts):
    """Build an artificial RENPHO counter frame with a CCITT checksum."""
    from binascii import crc_hqx
    frame = bytearray(25)
    frame[1] = 0x50
    struct.pack_into(">HI", frame, 6, watts * 10, distance)
    struct.pack_into(">I", frame, 17, calories)
    frame += crc_hqx(frame, 0xffff).to_bytes(2, "big")
    return bytes(frame).replace(b"\xdb", b"\xdb\xdd").replace(b"\xc0", b"\xdb\xdc") + b"\xc0"


def replay(machine):
    """Generate protocol examples in memory. No files or human readings."""
    parser, out = Parser(machine), []
    for second in range(180):
        if machine == BIKE:
            power = 40 if second < 90 else 60
            resistance = 20 if second < 90 else 30
            parser.feed(RENPHO_STATUS, bike_frame(1000 + 5*second, 2000 + 60*second, power))
            packet = struct.pack("<HHHhh", 0x64, 1800, 100, resistance, power)
            reading = parser.feed(BIKE_DATA, packet)
        else:
            steps = bytearray(17)
            steps[:3] = bytes([2, 0x51, 3])
            struct.pack_into("<H", steps, 11, second * 2)
            steps[-2], steps[-1] = reduce(xor, steps[1:-2]), 3
            parser.feed(FITSHOW_STATUS, steps)
            packet = struct.pack("<HH", 0x18c, 360) + second.to_bytes(3, "little")
            packet += struct.pack("<hhHHBB", 50 if second >= 90 else 0, 0,
                                  second // 15, 0, 0, 90 + second % 11)
            reading = parser.feed(TREADMILL_DATA, packet)
        out.append((T0 + second, reading))
    return out


@pytest.fixture
def store(tmp_path):
    return Store(tmp_path / "test.db")
