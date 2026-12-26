import pytest
from conftest import BIKE, T0, TREADMILL, replay

from workout_tracker.live import recent
from workout_tracker.sessions import Session, summarize


def run(machine, store, readings, weight_kg=None):
    s = Session(machine, store, T0, weight_kg)
    for t, r in readings:
        s.reading(t, r)
    return s


def test_recorded_ride(store):
    s = run(BIKE, store, replay(BIKE))
    s.tick(s.last_moving + 61)
    [w] = recent(store.db)
    assert w["moving_s"] == pytest.approx(184, abs=2)
    assert w["avg_power_w"] == pytest.approx(50, abs=3)
    assert w["avg_cadence_rpm"] == pytest.approx(46, abs=3)
    assert w["kcal_estimate"] == pytest.approx(9.5, abs=1)
    assert w["machine_distance_m"] == pytest.approx(w["distance_m"], rel=0.05)
    assert w["machine_kcal"] == pytest.approx(11.4, abs=0.5)
    assert {r["resistance"] for r in store.samples(w["id"])} >= {10, 15}


def test_recorded_walk(store):
    s = run(TREADMILL, store, replay(TREADMILL), weight_kg=75)
    assert s.active  # still inside the 2 minute grace period
    s.tick(s.last_moving + 121)
    [w] = recent(store.db)
    assert w["moving_s"] == pytest.approx(196, abs=3)
    assert w["machine_kcal"] == 9
    assert w["machine_distance_m"] == 128
    assert w["distance_m"] == pytest.approx(128, abs=16)
    assert w["max_incline_pct"] == 8
    assert w["max_heart_rate"] == 120
    assert w["steps_unconfirmed"] == pytest.approx(465, abs=10)
    assert w["kcal_estimate"] > 9  # hills count, unlike the machine's own number


def test_no_weight_means_no_treadmill_estimate(store):
    s = run(TREADMILL, store, replay(TREADMILL))
    s.close()
    assert recent(store.db)[0]["kcal_estimate"] is None


def bike(cadence, speed=15.0):
    return {"speed_kmh": speed, "cadence_rpm": cadence, "power_w": cadence, "resistance": 10, "incline_pct": None,
            "heart_rate": None, "machine_distance_m": None, "machine_kcal": None, "steps": None}


def test_coasting_flywheel_does_not_extend_a_ride(store):
    s = run(BIKE, store, [(T0 + i, bike(50)) for i in range(30)] + [(T0 + 30 + i, bike(0, 3.0)) for i in range(70)])
    assert not s.active
    assert recent(store.db)[0]["ended_at"] == T0 + 29


def test_short_pause_is_one_workout_long_pause_is_two(store):
    ride = [(T0 + i, bike(50)) for i in range(30)]
    run(BIKE, store, ride + [(t + 70, r) for t, r in ride] + [(t + 300, r) for t, r in ride]).close()
    assert len(recent(store.db)) == 2


def test_bump_is_ignored(store):
    run(BIKE, store, [(T0 + i, bike(20)) for i in range(5)]).close()
    assert recent(store.db) == [] and store.unfinished(BIKE) == []


def test_restart_mid_ride_resumes_it(store):
    first = run(BIKE, store, [(T0 + i, bike(50)) for i in range(30)])
    second = Session(BIKE, store, T0 + 45)
    assert second.id == first.id
    second.reading(T0 + 46, bike(50))
    second.close()
    assert len(recent(store.db)) == 1


def test_ride_left_open_by_a_crash_is_saved_later(store):
    run(BIKE, store, [(T0 + i, bike(50)) for i in range(30)])
    assert not Session(BIKE, store, T0 + 9999).active
    assert recent(store.db)[0]["ended_at"] == T0 + 29


def test_connection_gap_is_not_counted_as_moving():
    rows = [{"t": t, **bike(50)} for t in (0, 1, 2, 40, 41)]
    assert summarize("bike", rows)["moving_s"] == 7


def test_database_from_first_release_is_upgraded(tmp_path):
    import sqlite3

    from workout_tracker.store import SAMPLE, Store
    old = sqlite3.connect(tmp_path / "old.db")
    old.execute(f"CREATE TABLE samples (workout_id INTEGER, t REAL, {', '.join(f'{c} REAL' for c in SAMPLE)}, "
                "PRIMARY KEY (workout_id, t)) WITHOUT ROWID")
    old.close()
    store = Store(tmp_path / "old.db")
    store.add(store.start(BIKE, T0), T0, bike(50) | {"vendor_raw": "0050"})
    assert store.samples(1)[0]["vendor_raw"] == "0050"
