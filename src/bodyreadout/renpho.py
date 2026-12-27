"""Extra data from RENPHO AI bikes (vendor notifications, read-only).

Worked out from recordings, not from a published spec. Frames are SLIP-escaped
and end in 0xC0, with a CRC-16/CCITT-FALSE before it. Fields are big-endian:

    3      cadence, rpm
    4-5    speed, 0.001 km/h
    6-7    power, 0.1 W
    8-11   lifetime distance, m      (matches speed over time within 1%)
    14-15  resistance, 0.5 N·m
    17-20  lifetime energy, cal      (matches power over time at 20% efficiency)
    23-24  probably temperature, 0.1 °C: rises while riding, falls after
"""


def _crc(data):
    crc = 0xFFFF
    for byte in data:
        crc ^= byte << 8
        for _ in range(8):
            crc = (crc << 1 ^ 0x1021 if crc & 0x8000 else crc << 1) & 0xFFFF
    return crc


def decode(data):
    b = bytes(data)
    if not b or b[-1] != 0xC0:
        return None
    b = b[:-1].replace(b"\xdb\xdc", b"\xc0").replace(b"\xdb\xdd", b"\xdb")
    if len(b) != 27 or b[1] != 0x50 or _crc(b[:-2]) != int.from_bytes(b[-2:], "big"):
        return None
    return {
        "power_w": int.from_bytes(b[6:8], "big") / 10,
        "machine_distance_m": int.from_bytes(b[8:12], "big"),
        "machine_kcal": int.from_bytes(b[17:21], "big") / 1000,
        "vendor_raw": b.hex(),
    }
