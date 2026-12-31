import pytest
from conftest import T0

from bodyreadout import strength as st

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
    assert st.history(db, (T0, T0+60)) == [h]
    assert st.history(db, (T0-60, T0)) == []
    assert h["moving_s"] == 60 and h["exercises"][0]["amounts"] == [10]


@pytest.mark.parametrize("joint", st.JOINTS)
def test_an_injury_is_never_loaded(joint):
    plan = st.routine([joint])
    assert len(plan) >= 4 and not any(joint in e.strains for e in plan)


def test_elbow_routine_needs_no_weights(db):
    try:
        st.spare(["elbow"])
        assert [e["load"] for e in st.state(db)["plan"]] == ["no weight"] * 5
        session(db, T0)
        assert not st.state(db)["active"] and len(st.history(db)[0]["exercises"]) == 5
    finally:
        st.spare([])


def test_every_exercise_has_a_figure():
    from pathlib import Path
    poses = (Path(st.__file__).parent / "static/figure.js").read_text()
    assert all(f"  {e}: {{" in poses for e in st.BY_ID)


def test_misspelled_joint_is_refused(tmp_path):
    from bodyreadout import config
    path = tmp_path / "config.toml"
    path.write_text('avoid = ["elbo"]')
    with pytest.raises(ValueError, match="elbo"):
        config.load(path)


def test_watch_confirms_only_active_prompt(db, tmp_path):
    path = tmp_path / "test.db"
    assert st.watch_request(path, "current") == {"status": "inactive"}
    st.start(db, T0)
    first = st.watch_request(path, "current")
    assert first["exercise"] == "goblet_squat" and first["number"] == 1
    assert st.state(db)["done"] == 0
    for bad in ("0 ok", "601 easy", "10 skip", "8 none", "8", "8.0 hard"):
        with pytest.raises(ValueError):
            st.watch_request(path, first["key"] + " " + bad)
    command = first["key"] + " 8 hard"
    assert st.watch_request(path, command)["status"] == "saved"
    assert st.watch_request(path, command)["status"] == "changed"
    second = st.watch_request(path, "current")
    assert second["number"] == 2
    st.log_set(db, 1, 9, "ok")
    assert st.watch_request(path, second["key"] + " 10 ok")["status"] == "changed"
    st.finish(db)
    assert st.history(db)[0]["exercises"][0]["amounts"] == [8, 9]
    st.start(db, T0 + 7200)
    assert st.watch_request(path, command)["status"] == "changed"
    assert st.state(db)["done"] == 0


def test_watch_does_not_count_timed_holds(db, tmp_path):
    st.start(db, T0)
    while (s := st.state(db))["exercise"]["unit"] == "reps":
        st.log_set(db, s["done"], 0, "skip")
    assert st.watch_request(tmp_path / "test.db", "current") == {"status": "inactive"}
