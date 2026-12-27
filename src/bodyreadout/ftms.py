"""Decode read-only FTMS workout notifications by flags."""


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
    5: [("pace_raw", 2, False, 1, None)],
    6: [("avg_pace_raw", 2, False, 1, None)],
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


ROWER = {
    1: [("avg_strokes", 1, False, 0.5, None)],
    2: BIKE[4],
    3: [("pace_500m_s", 2, False, 1, 0xFFFF)],
    4: [("avg_pace_500m_s", 2, False, 1, 0xFFFF)],
    5: BIKE[6], 6: BIKE[7], 7: BIKE[5],
    **{bit: BIKE[bit] for bit in range(8, 13)},
}
CROSS_TRAINER = {
    1: TREADMILL[1], 2: TREADMILL[2],
    3: [("rate_per_min", 2, False, 1, 0xFFFF), ("avg_steps", 2, False, 1, 0xFFFF)],
    4: [("strides", 2, False, 1, None)],
    5: TREADMILL[4], 6: TREADMILL[3],
    **{bit + 2: BIKE[bit] for bit in range(5, 13)},
    15: [],  # direction flag has no payload
}


def decode(data, table):
    r = Reader(data)
    width = 3 if table is CROSS_TRAINER else 2
    flags = r.take(width)
    out = {"flags": flags}
    if not flags & 1:  # final fragment contains speed or stroke rate and count
        if table is ROWER:
            out["rate_per_min"] = r.take(1) * 0.5
            out["strokes"] = r.take(2)
        else:
            out["speed_kmh"] = round(r.take(2) * 0.01, 2)
    fields = []
    for bit in range(1, width * 8):
        if flags >> bit & 1:
            if bit not in table:
                raise ValueError(f"unsupported flag bit {bit}")
            fields.extend(table[bit])
    # Older and newer FTMS layouts use different widths. Only select a
    # compact layout if the entire record fits, including all later fields.
    variable = {"resistance_raw", "pace_raw", "avg_pace_raw"}
    count = sum(name in variable for name, *_ in fields)
    expected = r.pos + sum(field[1] for field in fields)
    compact = count and len(r.data) == expected - count
    if table is TREADMILL and count and not compact and len(r.data) != expected:
        raise ValueError("ambiguous pace width")
    for name, size, signed, scale, missing in fields:
        if compact and name in variable:
            size, signed = 1, False
        raw = r.take(size, signed)
        out[name] = None if raw == missing else round(raw * scale, 2)
    if r.pos != len(r.data):
        out["extra"] = r.data[r.pos:].hex()
    return out


def decode_treadmill(data):
    return decode(data, TREADMILL)


def decode_bike(data):
    return decode(data, BIKE)


def decode_rower(data):
    out = decode(data, ROWER)
    if pace := out.get("pace_500m_s"):
        out["speed_kmh"] = 1800 / pace
    return out


def decode_elliptical(data):
    return decode(data, CROSS_TRAINER)
