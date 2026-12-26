import pytest
from conftest import BIKE, T0

from workout_tracker import routes


@pytest.fixture
def db(store):
    return store.db


def ride(store, metres):
    store.finish(store.start(BIKE, T0), T0 + 60, {"moving_s": 60, "distance_m": metres})


def test_route_files_are_sound():
    assert set(routes.load()) == {"acadia", "blue-ridge", "grand-canyon"}
    for r in routes.load().values():
        steps = [abs(b[2] - a[2]) / r["step_m"] for a, b in zip(r["points"], r["points"][1:])]
        assert max(steps) < 0.12 and "OpenStreetMap" in r["credit"]


def test_progress_carries_over_and_counts_only_from_the_choice(store, db):
    ride(store, 5000)
    routes.choose(db, "bike", "acadia", live_m=300)
    assert routes.current(db, "bike", 300)["position_m"] == 0
    ride(store, 2300)
    assert routes.current(db, "bike", 500)["position_m"] == 2500
    assert routes.current(db, "treadmill") is None


def test_loops_go_around_and_roads_end(store, db):
    for name, loop in (("acadia", True), ("blue-ridge", False)):
        routes.choose(db, "bike", name)
        total = routes.length(routes.load()[name])
        ride(store, total + 100)
        here = routes.current(db, "bike")
        assert here["finished"] and here["position_m"] == (100 if loop else total)


def test_rejects_wrong_choices(db):
    for kind, route in (("treadmill", "acadia"), ("bike", "../config")):
        with pytest.raises(ValueError):
            routes.choose(db, kind, route)
