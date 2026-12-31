import os
import asyncio
import json
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone

import pytest

from bodyreadout import health


def iso(t):
    return datetime.fromtimestamp(t, timezone.utc).isoformat().replace("+00:00", "Z")


def night(end, id="a", deep=3600):
    return {"session_end_time": iso(end), "duration_seconds": 28800, "metadata": {"id": id}, "stages": [
        {"stage": "4", "duration_seconds": 18000}, {"stage": "STAGE_TYPE_DEEP", "duration_seconds": deep},
        {"stage": "6", "duration_seconds": 5400}, {"stage": "1", "duration_seconds": 1800}]}


def test_edited_nights_replace_and_deleted_ones_go(store):
    end = time.time() - 3600
    health.save(store.db, {"sleep": [night(end)], "steps": [{"count": 5}],
                           "resting_heart_rate": [{"bpm": 58, "time": iso(end)}]})
    health.save(store.db, {"sleep": [night(end, deep=7200)]})
    [n] = health.nights(store.db, end - 86400)
    assert n["slept_hours"] == 8.5 and n["deep_hours"] == 2 and n["resting_heart_rate"] == 58
    health.save(store.db, {"deleted": [{"type": "sleep", "id": "a"}]})
    assert "slept_hours" not in health.nights(store.db, end - 86400)[0]


def test_needs_the_password(store, tmp_path, monkeypatch):
    import threading
    from bodyreadout import web
    from bodyreadout.config import Config
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path / "home"))
    server = web.make_server(tmp_path / "test.db", Config(), 0)
    threading.Thread(target=server.serve_forever, daemon=True).start()

    def send(body, **headers):
        url = f"http://127.0.0.1:{server.server_port}/health"
        try:
            return urllib.request.urlopen(urllib.request.Request(url, json.dumps(body).encode(), headers)).status
        except urllib.error.HTTPError as e:
            return e.code

    good = {"X-Workout-Token": health.token()}
    body = {"sleep": [night(time.time())]}
    assert [send(body), send(body, **{"X-Workout-Token": "guess"}), send({"sleep": [{}]}, **good), send(body, **good)] \
        == [403, 403, 400, 200]
    if os.name != "nt":
        assert (tmp_path / "home/health-token").stat().st_mode & 0o077 == 0
    server.shutdown()


def test_ai_tools_read_real_shapes(tmp_path, monkeypatch):
    ai = pytest.importorskip("bodyreadout.ai")
    from conftest import BIKE, replay
    from bodyreadout.sessions import Session
    from bodyreadout.store import Store
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path))
    store, shift = Store(tmp_path / "workouts.db"), time.time() - 7200 - 1_700_000_000
    s = Session(BIKE, store, 0)
    for t, r in replay(BIKE):
        s.reading(t + shift, r)
    s.close()
    health.save(store.db, {"sleep": [night(time.time())]})
    [w] = ai.list_workouts()
    assert w["kind"] == "ride" and w["avg_power_w"] == pytest.approx(50, abs=3)
    assert ai.workout_minutes(w["id"])[1]["watts"] > 30
    assert ai.training_summary()["workouts_ever"] == 1
    assert ai.sleep_and_recovery()["nights"][0]["slept_hours"] == 7.5
    assert {t.name for t in asyncio.run(ai.server.list_tools())} == {
        "training_summary", "list_workouts", "workout_minutes", "sleep_and_recovery",
        "pulse_nights", "pulse_trends", "workout_recovery",
        "heartbeat_intervals", "pressure_readings", "snoring_events", "sleep_stages", "cardiac_event_context", "cuff_ring_comparison",
        "watch_recordings", "watch_minutes", "watch_raw", "ring_recordings", "ring_raw", "compare_nights", "blood_pressure", "blood_sugar", "meal_glucose", "body_weight", "phone_use",
        "investigate_cuff_event", "analyze_daily", "rhythm_events", "rhythm_trends", "rhythm_summary", "rhythm_correlations", "ecg_recordings",
        "latest_blood_sugar", "latest_blood_pressure", "latest_body_weight", "arrival_status",
        "workout_status", "live_workout", "show_on_workout_screen"}
