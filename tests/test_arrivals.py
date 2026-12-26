import json
import os
import sys
import time

import pytest

from test_watch import part
from workout_tracker import arrivals, health, watch
from workout_tracker.config import Machine
from workout_tracker.store import Store

AT = 1_800_000_000_000
NS = 1_000_000_000


@pytest.fixture
def home(tmp_path, monkeypatch):
    monkeypatch.setenv("WORKOUT_TRACKER_HOME", str(tmp_path / "home"))
    monkeypatch.setattr(watch, "FOLDER", tmp_path / "phone/sessions")
    return tmp_path / "phone"


def put(home, folder, name, doc):
    (home / folder).mkdir(parents=True, exist_ok=True)
    (home / folder / "new").write_text(json.dumps(doc))
    os.replace(home / folder / "new", home / folder / name)


def weigh(home, kg, at=AT):
    put(home, "weight", f"{at}.json", {"kind": "weight-v1", "at": at, "kg": kg, "source": "test"})


def test_no_data_is_an_empty_answer(home):
    assert arrivals.current() == {}


def test_new_corrected_and_removed_records_change_only_their_kind(home):
    put(home, "glucose", "1.json", {"kind": "glucose-v1", "at": AT, "mg_dl": 123, "when": None, "source": "manual"})
    put(home, "pressure", "1.json", {"kind": "pressure-v1", "at": AT, "systolic": 121, "diastolic": 77})
    weigh(home, 71.23)
    first = arrivals.current()
    assert set(first) == {"weight", "blood_sugar", "blood_pressure"}
    weigh(home, 71.23)  # the same again, in a new file
    assert arrivals.current() == first
    weigh(home, 72.34)
    second = arrivals.current()
    assert second["weight"]["version"] != first["weight"]["version"] and second["blood_sugar"] == first["blood_sugar"]
    weigh(home, 73.45, AT - 86_400_000)  # an old import is news, but its date doesn't move
    third = arrivals.current()
    assert third["weight"]["version"] != second["weight"]["version"]
    assert third["weight"]["measured_until"] == second["weight"]["measured_until"]
    (home / "weight" / f"{AT - 86_400_000}.json").unlink()
    assert arrivals.current() == second
    arrivals._files.clear()  # as after a restart
    assert arrivals.current() == second


def test_no_health_value_is_shown(home):
    weigh(home, 71.23)
    put(home, "pressure", "1.json", {"kind": "pressure-v1", "at": AT, "systolic": 121, "diastolic": 77})
    for entry in arrivals.current().values():
        assert set(entry) == {"version", "measured_until"}
        assert len(entry["version"]) == 32 and int(entry["version"], 16)
        assert time.strptime(entry["measured_until"], "%Y-%m-%dT%H:%M:%S%z")


def test_a_workout_arrives_when_it_ends(home):
    (home.parent / "home").mkdir(exist_ok=True)
    store = Store(home.parent / "home/workouts.db")
    w = store.start(Machine("bike", "TEST"), AT / 1000)
    store.add(w, AT / 1000 + 1, {})
    assert arrivals.current() == {}
    store.finish(w, AT / 1000 + 600, {})
    first = arrivals.current()
    assert set(first) == {"workout"}
    health.save(store.db, {"sleep": [{"session_end_time": "2026-01-02T07:00:00+00:00", "duration_seconds": 3600, "stages": []}]})
    assert arrivals.current()["workout"] == first["workout"] and "night" in arrivals.current()
    store.discard(w)
    assert "workout" not in arrivals.current()


def test_a_night_arrives_when_it_ends_and_hourly_checks_are_not_news(home):
    part(home / "sessions", 0, ["0 -1 0 1 5"])
    first = arrivals.current()
    assert set(first) == {"watch_recording"}
    part(home / "sessions", 1, [f"{4000 * NS} -1 0 1 5", f"{4001 * NS} -2 0 1"])
    done = arrivals.current()
    assert done["watch_recording"]["version"] != first["watch_recording"]["version"] and "night" in done
    put(home, "health", "1-oxygen-check.json", {"kind": "oxygen-check", "start": AT, "end": AT + 1, "count": 0})
    assert arrivals.current() == done
    put(home, "health", "1-stage.json", {"kind": "stage", "start": AT, "end": AT + 1, "records": [[AT, "light", AT + 60_000]]})
    slept = arrivals.current()
    assert slept["night"]["version"] != done["night"]["version"]
    put(home, "health", "1-stage.json", {"kind": "stage", "start": AT, "end": AT + 9, "records": [[AT, "light", AT + 60_000]]})
    assert arrivals.current() == slept


def test_the_library_still_has_the_private_part_we_use():
    ai = pytest.importorskip("workout_tracker.ai")
    low = getattr(ai.server, "_lowlevel_server", None)
    assert low is not None, "mcp moved _lowlevel_server: ai.py needs a new way to serve resources/subscribe"
    assert low.create_initialization_options().capabilities.resources.subscribe, "resources/subscribe is no longer advertised"


SERVER = """
import sys
from pathlib import Path
from workout_tracker import ai, watch
watch.FOLDER = Path(sys.argv[1])
ai.CHECK, ai.GATHER = .1, .5
ai.run()
"""


def test_a_real_client_hears_once_per_change(home):
    """The whole path, over stdio, speaking the older protocol as plain lines of JSON."""
    pytest.importorskip("mcp")
    import queue
    import subprocess
    import threading
    weigh(home, 71.23)
    p = subprocess.Popen([sys.executable, "-c", SERVER, str(home / "sessions")], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                         stderr=subprocess.PIPE, text=True, env=dict(os.environ))
    lines = queue.Queue()
    threading.Thread(target=lambda: [lines.put(json.loads(x)) for x in p.stdout], daemon=True).start()

    def send(method, params, number=None):
        p.stdin.write(json.dumps({"jsonrpc": "2.0", "method": method, "params": params} | ({"id": number} if number else {})) + "\n")
        p.stdin.flush()
        return lines.get(timeout=20) if number else None

    def quiet(seconds):
        with pytest.raises(queue.Empty):
            lines.get(timeout=seconds)

    uri = {"uri": "bodybase://arrivals"}
    try:
        hello = send("initialize", {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "t", "version": "1"}}, 1)
        assert hello["result"]["protocolVersion"] == "2025-06-18" and hello["result"]["capabilities"]["resources"]["subscribe"]
        send("notifications/initialized", {})
        assert send("resources/subscribe", {"uri": "bodybase://other"}, 2)["error"]
        assert send("resources/subscribe", uri, 3)["result"] == {}
        assert send("resources/subscribe", uri, 4)["result"] == {}  # twice must not mean two announcements
        before = json.loads(send("resources/read", uri, 5)["result"]["contents"][0]["text"])
        quiet(.6)
        weigh(home, 72.34)
        weigh(home, 72.35, AT + 1000)
        heard = lines.get(timeout=20)
        assert heard["method"] == "notifications/resources/updated" and heard["params"] == uri
        quiet(1.2)
        after = json.loads(send("resources/read", uri, 6)["result"]["contents"][0]["text"])
        assert after["weight"]["version"] != before["weight"]["version"]
        weigh(home, 72.35, AT + 1000)
        quiet(1.2)
        assert send("resources/unsubscribe", uri, 7)["result"] == {}
        weigh(home, 75)
        quiet(1.2)
        p.stdin.close()
        assert p.wait(timeout=10) == 0
        assert p.stderr.read() == ""
    finally:
        p.kill()
