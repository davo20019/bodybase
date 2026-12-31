"""Measurement contracts shared by phone adapters and read-only MCP discovery.

Only built-in code can register readers. A device supplies measurements, never
tool names, permissions, code, filesystem locations or display strings.
"""
from collections.abc import Callable
from dataclasses import dataclass
import time

from bodyreadout import cardiac, glucose, latest, pressure, queries, weight
import sensor_streams


@dataclass(frozen=True)
class Profile:
    permission: str
    readers: tuple
    latest: tuple = ()
    # Single observations use a canonical schema. Stream profiles use the
    # recording or journal writer for their type instead.
    fields: tuple = ()
    valid: Callable[[dict], bool] | None = None


PROFILES = {
    "weight": Profile("home", (queries.body_weight,), (latest.body_weight,),
                      ("kg",), weight._valid),
    "pressure": Profile("home", (queries.blood_pressure, queries.pressure_readings),
                        (latest.blood_pressure,), ("systolic", "diastolic", "pulse", "irregular"), pressure._valid),
    "glucose": Profile("glucose", (queries.blood_sugar,), (latest.blood_sugar,),
                       ("mg_dl", "when"), glucose._valid),
    "workout": Profile("training", (queries.training_summary, queries.list_workouts,
                                    queries.workout_minutes, queries.workout_recovery)),
    "sleep": Profile("sleep", (queries.compare_nights, queries.pulse_nights, queries.pulse_trends,
                               queries.sleep_and_recovery, queries.sleep_stages, queries.snoring_events)),
    "watch": Profile("sleep", (queries.watch_recordings, queries.watch_minutes)),
    "oximetry": Profile("sleep", (queries.ring_recordings,)),
    "watch_samples": Profile("raw", (queries.watch_raw, queries.heartbeat_intervals)),
    "oximetry_samples": Profile("raw", (queries.ring_raw,)),
    "cardiac": Profile("cardiac_sensors", sensor_streams.READERS),
    "cuff_ring": Profile("cuff_ring", (cardiac.cuff_ring_comparison,)),
}


def catalog(live_workout, live_oximeter, ring_coverage):
    profiles = dict(PROFILES, live_workout=Profile("live", (live_workout,)),
                    live_oximetry=Profile("oximeter", (live_oximeter,)),
                    ring_coverage=Profile("ring_coverage", (ring_coverage,)))
    groups, resources, signals = {}, {}, {}
    for signal, profile in profiles.items():
        key = profile.permission
        groups[key] = groups.get(key, ()) + profile.readers
        if profile.latest:
            resources[key] = resources.get(key, ()) + profile.latest
        for reader in profile.readers + profile.latest:
            if reader in signals:
                raise ValueError("Duplicate sensor reader")
            signals[reader] = signal
    return groups, resources, signals


def save_observation(home, packet):
    """Local adapter API. Normalize into existing records under the host write lock."""
    from reading_store import store_reading
    if set(packet) != {"kind", "profile", "at", "values"} or packet["kind"] != "measurement-v1":
        raise ValueError("Expected measurement-v1")
    name, at, values = packet["profile"], packet["at"], packet["values"]
    profile = PROFILES.get(name) if isinstance(name, str) else None
    if (not profile or not profile.fields or type(values) is not dict
            or set(values) != set(profile.fields) or type(at) is not int
            or at > time.time_ns() // 1_000_000 + 120000):
        raise ValueError("Invalid measurement fields")
    record = dict(values, kind=name+"-v1", at=at, source="Device adapter")
    if not profile.valid(record) or (values.get("irregular") is not None and type(values["irregular"]) is not bool):
        raise ValueError("Invalid measurement values")
    store_reading(home/name, record)
