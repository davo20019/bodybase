"""Decides when a workout starts and ends, and summarizes it."""
import logging

log = logging.getLogger(__name__)
END_AFTER = {"bike": 60, "treadmill": 120, "rower": 60, "elliptical": 60}  # seconds without movement
MIN_MOVING = 20     # shorter than this is a bump, not a workout
MAX_STEP = 3        # longest gap between readings that still counts as moving
HR_SETTLE = 8       # hand sensors read low at first


def is_moving(kind, r):
    # Bikes keep reporting speed while the flywheel coasts, so trust cadence.
    if kind == "bike" and r["cadence_rpm"] is not None:
        return r["cadence_rpm"] > 0
    if kind == "rower":
        return (r["rate_per_min"] or 0) > 0
    if kind == "elliptical" and r["rate_per_min"]:
        return True
    return (r["speed_kmh"] or 0) > 0


def _increase(rows, column):
    """Total growth of a counter, tolerating resets."""
    values = [r[column] for r in rows if r[column] is not None]
    if not values:
        return None
    return sum(max(b - a, 0) for a, b in zip(values, values[1:]))


def _settled_heart_rate(rows):
    out, since = [], None
    for r in rows:
        if r["heart_rate"] is None:
            since = None
            continue
        since = r["t"] if since is None else since
        if r["t"] - since >= HR_SETTLE:
            out.append((1, r["heart_rate"]))
    return out


def _kcal(kind, moving, weight_kg):
    if kind == "bike":
        if any(r["power_w"] is None for _, r in moving):
            return None
        joules = sum(dt * r["power_w"] for dt, r in moving)
        return joules / 4184 / 0.24  # typical human efficiency, about 24%
    if kind != "treadmill" or not weight_kg:
        return None
    total = 0
    for dt, r in moving:  # ACSM walking and running equations
        speed, grade = r["speed_kmh"] * 1000 / 60, (r["incline_pct"] or 0) / 100
        walking = speed < 134
        vo2 = 3.5 + (0.1 * speed + 1.8 * speed * grade if walking else 0.2 * speed + 0.9 * speed * grade)
        total += vo2 * weight_kg / 1000 * 5 * dt / 60
    return total


def summarize(kind, rows, weight_kg=None):
    moving = []
    for i, r in enumerate(rows):
        if is_moving(kind, r):
            step = r["t"] - rows[i - 1]["t"] if i else 1
            moving.append((min(step, MAX_STEP), r))

    def pairs(column):
        return [(dt, r[column]) for dt, r in moving if r[column] is not None]

    def mean(p):
        return sum(dt * v for dt, v in p) / sum(dt for dt, _ in p) if p else None

    def peak(p):
        return max((v for _, v in p), default=None)

    speed, power, incline, hr = pairs("speed_kmh"), pairs("power_w"), pairs("incline_pct"), _settled_heart_rate(rows)
    distance = sum(dt * v / 3.6 for dt, v in speed)
    if kind in ("rower", "elliptical") and len(speed) < len(moving):
        distance = _increase(rows, "machine_distance_m")
    return {
        "moving_s": sum(dt for dt, _ in moving),
        "distance_m": distance,
        "avg_rate_per_min": mean(pairs("rate_per_min")) if kind in ("rower", "elliptical") else None,
        "avg_speed_kmh": mean(speed), "max_speed_kmh": peak(speed),
        "avg_power_w": mean(power), "max_power_w": peak(power),
        "avg_cadence_rpm": mean(pairs("cadence_rpm")),
        "avg_incline_pct": mean(incline), "max_incline_pct": peak(incline),
        "avg_heart_rate": mean(hr), "max_heart_rate": peak(hr),
        "kcal_estimate": _kcal(kind, moving, weight_kg) if moving else None,
        "machine_kcal": _increase(rows, "machine_kcal"),
        "machine_distance_m": _increase(rows, "machine_distance_m"),
        "steps_unconfirmed": _increase(rows, "steps"),
    }


class Session:
    """Tracks the current workout on one machine."""

    def __init__(self, machine, store, now, weight_kg=None):
        self.machine, self.store, self.weight_kg = machine, store, weight_kg
        self.id = self.started = self.last_moving = self.latest = None
        for w in store.unfinished(machine):  # left open by a crash or restart
            self._close()
            moving = [r["t"] for r in store.samples(w["id"]) if is_moving(machine.kind, r)]
            self.id, self.started = w["id"], w["started_at"]
            self.last_moving = moving[-1] if moving else w["started_at"]
        self.tick(now)

    @property
    def active(self):
        return self.id is not None

    def reading(self, t, r):
        self.tick(t)
        if is_moving(self.machine.kind, r):
            if not self.active:
                self.id, self.started = self.store.start(self.machine, t), t
                log.info("%s: workout started", self.machine.name)
            self.last_moving = t
        if self.active:
            self.latest = r
            self.store.add(self.id, t, r)

    def tick(self, now):
        if self.active and now - self.last_moving > END_AFTER[self.machine.kind]:
            self._close()

    def close(self):
        self._close()

    def _close(self):
        if not self.active:
            return
        rows = [r for r in self.store.samples(self.id) if r["t"] <= self.last_moving]
        summary = summarize(self.machine.kind, rows, self.weight_kg)
        if summary["moving_s"] < MIN_MOVING:
            log.info("%s: ignored %.0fs of movement", self.machine.name, summary["moving_s"])
            self.store.discard(self.id)
        else:
            log.info("%s: workout saved, %.0fs moving", self.machine.name, summary["moving_s"])
            self.store.finish(self.id, self.last_moving, summary)
        self.id = self.started = self.last_moving = self.latest = None
