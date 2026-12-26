import gzip
import os
import sqlite3

import pytest
from conftest import BIKE, T0, replay

from workout_tracker import backup
from workout_tracker.config import Config
from workout_tracker.service import Service
from workout_tracker.sessions import Session

DAY = 86400


@pytest.fixture
def db(store, tmp_path):
    s = Session(BIKE, store, T0)
    for t, r in replay(BIKE):
        s.reading(t, r)
    s.close()
    return tmp_path / "test.db"


def test_restored_copy_matches_while_recording(db, store, tmp_path):
    s = Session(BIKE, store, T0 + DAY)  # a workout is in progress, uncheckpointed
    s.reading(T0 + DAY, next(r for _, r in replay(BIKE) if r["cadence_rpm"]))
    out = tmp_path / "restored.db"
    out.write_bytes(gzip.decompress(backup.make(db, tmp_path / "b").read_bytes()))
    for table in ("workouts", "samples"):
        query = f"SELECT * FROM {table}"
        assert sqlite3.connect(out).execute(query).fetchall() == sqlite3.connect(db).execute(query).fetchall()


def test_due_only_after_a_new_workout(db, tmp_path):
    folder = tmp_path / "b"
    assert backup.is_due(db, folder)
    copy = backup.make(db, folder)
    assert not backup.is_due(db, folder)
    os.utime(copy, (T0, T0))
    assert backup.is_due(db, folder)


def test_a_bad_copy_never_replaces_a_good_one(db, tmp_path, monkeypatch):
    good = backup.make(db, tmp_path / "b", now=T0).read_bytes()
    monkeypatch.setattr(backup, "check", lambda _: 1 / 0)
    with pytest.raises(ZeroDivisionError):
        backup.make(db, tmp_path / "b", now=T0)
    assert [p.read_bytes() for p in (tmp_path / "b").iterdir()] == [good]


def test_keeps_two_weeks_and_one_per_month(tmp_path):
    names = [f"workouts-2026-{m:02}-{d:02}.db.gz" for m in (1, 2, 3) for d in range(1, 29)]
    for n in [*names, "my-notes.txt"]:
        (tmp_path / n).touch()
    backup.prune(tmp_path)
    left = sorted(p.name for p in tmp_path.iterdir())
    assert left == ["my-notes.txt", "workouts-2026-01-28.db.gz", "workouts-2026-02-28.db.gz", *names[-14:]]


def test_failure_is_flagged_and_clears(db, tmp_path):
    (tmp_path / "file").touch()
    s = Service(Config(backup_folder=tmp_path / "file"), db)
    s.back_up_if_due()
    assert s.backup_failed
    s.backup_folder = tmp_path / "b"
    s.back_up_if_due()
    assert not s.backup_failed and len(backup.copies(tmp_path / "b")) == 1
