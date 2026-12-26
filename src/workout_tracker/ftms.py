"""Decode FTMS Treadmill Data (0x2ACD) and Indoor Bike Data (0x2AD2) by flags."""


class Reader:
    def __init__(self, data):
        self.data, self.pos = bytes(data), 0

    def take(self, size, signed=False):
        chunk = self.data[self.pos:self.pos + size]
        if len(chunk) < size:
            raise ValueError(f"truncated at byte {self.pos}: {self.data.hex()}")
        self.pos += size
        return int.from_bytes(chunk, "little", signed=signed)


# flag bit -> [(field, size, signed, scale, "not available" raw value)]
ENERGY = [("energy_kcal", 2, False, 1, 0xFFFF), ("energy_per_hour", 2, False, 1, 0xFFFF),
          ("energy_per_min", 1, False, 1, 0xFF)]
TREADMILL = {
    1: [("avg_speed_kmh", 2, False, 0.01, None)],
    2: [("distance_m", 3, False, 1, None)],
    3: [("incline_pct", 2, True, 0.1, 0x7FFF), ("ramp_deg", 2, True, 0.1, 0x7FFF)],
    4: [("elev_gain_m", 2, False, 0.1, None), ("elev_loss_m", 2, False, 0.1, None)],
    # bits 5 and 6 (pace) are unsupported: field width differs between spec revisions
    7: ENERGY,
    8: [("heart_rate", 1, False, 1, None)],
    9: [("met", 1, False, 0.1, None)],
    10: [("elapsed_s", 2, False, 1, None)],
    11: [("remaining_s", 2, False, 1, None)],
    12: [("force_n", 2, True, 1, 0x7FFF), ("power_w", 2, True, 1, 0x7FFF)],
}
BIKE = {
    1: [("avg_speed_kmh", 2, False, 0.01, None)],
    2: [("cadence_rpm", 2, False, 0.5, None)],
    3: [("avg_cadence_rpm", 2, False, 0.5, None)],
    4: [("distance_m", 3, False, 1, None)],
    5: [("resistance_raw", 2, True, 1, None)],
    6: [("power_w", 2, True, 1, None)],
    7: [("avg_power_w", 2, True, 1, None)],
    8: ENERGY,
    9: [("heart_rate", 1, False, 1, None)],
    10: [("met", 1, False, 0.1, None)],
    11: [("elapsed_s", 2, False, 1, None)],
    12: [("remaining_s", 2, False, 1, None)],
}


def decode(data, table):
    r = Reader(data)
    flags = r.take(2)
    out = {"flags": flags}
    if not flags & 1:  # bit 0 is inverted: 0 means speed IS present
        out["speed_kmh"] = round(r.take(2) * 0.01, 2)
    for bit in range(1, 16):
        if not flags >> bit & 1:
            continue
        if bit not in table:
            raise ValueError(f"unsupported flag bit {bit}: {bytes(data).hex()}")
        for name, size, signed, scale, missing in table[bit]:
            raw = r.take(size, signed)
            out[name] = None if raw == missing else round(raw * scale, 2)
    if r.pos != len(r.data):
        out["extra"] = r.data[r.pos:].hex()
    return out


def decode_treadmill(data):
    return decode(data, TREADMILL)


def decode_bike(data):
    return decode(data, BIKE)
