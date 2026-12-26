import pytest
from conftest import T0

from workout_tracker import strength as st

GOOD = "ok"


@pytest.fixture
def db(store):
    return store.db


def session(db, at, effort=GOOD, short=0):
    st.start(db, at)
    while (s := st.state(db, at))["exercise"]:
        at += 100
        st.log_set(db, s["done"], s["exercise"]["goal"] - short, effort, at)
    st.finish(db, at)


def goals(db):
    return [e["goal"] for e in st.state(db)["plan"]]


def test_walks_through_every_set(db):
    session(db, T0)
    rows = db.execute("SELECT exercise, count(*) FROM strength_sets GROUP BY exercise").fetchall()
    assert len(rows) == 6 and all(r[1] == 3 for r in rows)
    assert not st.state(db)["active"]


def test_progress_only_when_it_was_manageable(db):
    assert goals(db) == [10, 10, 10, 10, 8, 20]
    session(db, T0)
    assert goals(db) == [11, 11, 11, 11, 9, 25]
    session(db, T0 + 1e5, effort="hard")
    session(db, T0 + 2e5, short=1)
    assert goals(db) == [11, 11, 11, 11, 9, 25]
    for i in range(3, 20):
        session(db, T0 + i * 1e5)
    assert goals(db) == [15, 15, 15, 15, 12, 60]
    assert st.state(db)["plan"][0]["harder"]


def test_double_tap_counts_once_and_undo_removes_it(db):
    st.start(db, T0)
    st.log_set(db, 0, 10, GOOD, T0 + 1)
    st.log_set(db, 0, 10, GOOD, T0 + 1.1)
    assert st.state(db, T0 + 2)["done"] == 1
    st.undo(db)
    assert st.state(db, T0 + 2)["done"] == 0


def test_skip_moves_on_and_does_not_change_the_goal(db):
    st.start(db, T0)
    st.log_set(db, 0, 0, "skip", T0 + 1)
    s = st.state(db, T0 + 2)
    assert s["exercise"]["id"] == "row" and s["rest_left"] == 0
    st.finish(db, T0 + 3)
    assert db.execute("SELECT count(*) FROM strength_sessions").fetchone()[0] == 0  # nothing was done
    assert goals(db)[0] == 10


def test_forgotten_session_closes_at_the_last_set(db, tmp_path):
    path = tmp_path / "test.db"
    st.start(db, T0)
    st.log_set(db, 0, 10, GOOD, T0 + 60)
    assert st.active_id(path, T0 + 600)
    assert st.active_id(path, T0 + 60 + st.IDLE + 1) is None
    [h] = st.history(db)
    assert h["moving_s"] == 60 and h["exercises"][0]["amounts"] == [10]
