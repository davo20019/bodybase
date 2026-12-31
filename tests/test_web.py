import json
import threading
import urllib.error
import urllib.request

import pytest
from conftest import BIKE, T0, TREADMILL, replay

from bodyreadout import live, web
from bodyreadout.config import Config
from bodyreadout.sessions import Session


@pytest.fixture
def ride(store, tmp_path):
    readings = [(t, r) for t, r in replay(BIKE) if r["cadence_rpm"]]
    s = Session(BIKE, store, T0)
    for t, r in readings:
        s.reading(t, r)
    return s, readings[-1][0], tmp_path / "test.db"


def test_live_ride(ride):
    _, end, path = ride
    w = live.state(live.connect(path), now=end + 1)["live"]
    assert w["kind"] == "bike" and w["saves_in"] is None
    assert w["now"]["resistance"] == 15
    assert w["moving_s"] == 180
    assert 0.5 < w["ridge"][-1][0] < 0.7  # about 3 minutes into a 5 minute screen


def test_countdown_then_summary(ride):
    s, end, path = ride
    paused = live.state(live.connect(path), now=end + 20)["live"]
    assert paused["saves_in"] == 40 and paused["now"]["power_w"] is None
    s.tick(end + 61)
    after = live.state(live.connect(path), now=end + 62)
    assert after["live"] is None
    assert after["last"]["avg_power_w"] == pytest.approx(50, abs=3)
    assert after["week"]["workouts"] == 1


def test_most_recent_machine_wins(ride, store):
    _, end, path = ride
    walk = Session(TREADMILL, store, end)
    walk.reading(end + 10, replay(TREADMILL)[-60][1] | {"speed_kmh": 3.0})
    assert live.state(live.connect(path), now=end + 11)["live"]["kind"] == "treadmill"


def test_empty_database(store, tmp_path):
    s = live.state(live.connect(tmp_path / "test.db"))
    assert s["live"] is None and s["last"] is None


@pytest.fixture
def url(ride):
    server = web.make_server(ride[2], Config(), 0)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{server.server_port}"
    server.shutdown()


def fetch(url, **headers):
    return urllib.request.urlopen(urllib.request.Request(url, headers=headers))


def test_serves_page_and_state(url):
    assert b"<title>Workout</title>" in fetch(url).read()
    assert json.load(fetch(url + "/state"))["units"] == "mi"


def test_rejects_public_hostnames_and_unknown_paths(url):
    for request, code in ((lambda: fetch(url + "/state", Host="evil.example.com"), 403),
                          (lambda: fetch(url + "/../config.toml"), 404)):
        with pytest.raises(urllib.error.HTTPError) as e:
            request()
        assert e.value.code == code


def post(url, body, **headers):
    return json.load(urllib.request.urlopen(urllib.request.Request(url, json.dumps(body).encode(), headers)))


def test_other_websites_cannot_log_sets(url):
    ours = {"X-Workout": "1"}
    for path, body, headers, code in (("/strength/start", {}, {}, 403), ("/state", {}, ours, 404),
                                      ("/strength/start", {}, ours | {"Host": "evil.example.com"}, 403),
                                      ("/strength/set", {"n": 0}, ours, 400)):
        with pytest.raises(urllib.error.HTTPError) as e:
            post(url + path, body, **headers)
        assert e.value.code == code


def test_strength_from_phone_shows_on_tv(ride, url):
    s, end, _ = ride
    s.tick(end + 61)
    post(url + "/strength/start", {}, **{"X-Workout": "1"})
    post(url + "/strength/set", {"n": 0, "amount": 10, "effort": "ok"}, **{"X-Workout": "1"})
    tv = json.load(fetch(url + "/state"))["strength"]
    assert tv["set"] == 2 and tv["rest_left"] > 80


def test_reading_cannot_change_the_database(ride):
    import sqlite3
    with pytest.raises(sqlite3.OperationalError):
        live.connect(ride[2]).execute("ALTER TABLE samples ADD COLUMN oops")


def test_history_lists_saved_workouts_only(ride, url):
    s, end, _ = ride
    assert json.load(fetch(url + "/workouts"))["workouts"] == []
    s.tick(end + 61)
    [w] = json.load(fetch(url + "/workouts"))["workouts"]
    assert w["kind"] == "bike" and w["moving_s"] == 180
    start = int(w["started_at"])
    assert json.load(fetch(f"{url}/workouts?from={start}&until={start+10}"))["workouts"] == [w]
    assert json.load(fetch(f"{url}/workouts?from={start-10}&until={start}"))["workouts"] == []
    assert len(json.load(fetch(f"{url}/workouts/{w['id']}"))["ridge"]) > 10
    assert b"<title>Workout history</title>" in fetch(url + "/history").read()
    with pytest.raises(urllib.error.HTTPError):
        fetch(url + "/workouts/999")
