import asyncio

import pytest
from conftest import BIKE

from bodyreadout import coach, live
from bodyreadout.store import Store

START = 1_800_000_000


@pytest.fixture
def ride(tmp_path, monkeypatch):
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path))
    store = Store(tmp_path / "workouts.db")
    w = store.start(BIKE, START)

    def go(first, last, bpm, watts=60):
        for s in range(first, last):
            store.add(w, START + s, {"cadence_rpm": 60, "power_w": watts, "speed_kmh": 15, "heart_rate": bpm})
    go.end = lambda at: store.finish(w, at, {})
    go.path = tmp_path / "workouts.db"
    return go


ID = f"1-{START}"


def say(text, now):
    beat = coach.signal(now).get("beat", 1)
    return coach.say(ID, beat, text, now)


def shown(ride, at):
    return live.state(live.connect(ride.path), now=START + at)["live"]["coach"]


def test_a_message_shows_for_a_minute(ride):
    ride(0, 60, 100)
    assert shown(ride, 59) is None
    assert say("  Good\nrhythm. ", START + 59) == "Good rhythm."
    assert shown(ride, 60) == "Good rhythm."
    ride(60, 130, 100)
    with pytest.raises(ValueError, match="wait"):
        say("Again", START + 65)
    assert shown(ride, 129) is None


def test_only_short_text_during_a_workout(ride):
    with pytest.raises(ValueError, match="Not shown"):
        say("Hello", START)
    ride(0, 60, 100)
    for bad in ("", " \n", "x" * 91):
        with pytest.raises(ValueError, match="characters"):
            say(bad, START + 59)


def test_the_trackers_own_warning_comes_first(ride):
    ride(0, 360, 100)
    ride(360, 420, 118)
    say("Lovely day.", START + 419)
    assert shown(ride, 419) == coach.EASE_OFF


@pytest.mark.parametrize("bpm, watts", [(110, 60), (118, 80)])
def test_no_warning_for_a_small_rise_or_more_effort(ride, bpm, watts):
    ride(0, 360, 100)
    ride(360, 420, bpm, watts)
    assert shown(ride, 419) is None


def test_briefing(ride):
    assert coach.briefing(START) == {"active": False}
    ride(0, 120, 100)
    b = coach.briefing(START + 119)
    assert (b["id"], b["beat"]) == (ID, 1)
    assert b["active"] and b["harder_suggestions_allowed"] is False and len(b["recent_minutes"]) == 2
    assert b["now"]["timestamp_ms"] == (START + 119) * 1000 and b["now"]["heart_rate"] == 100
    assert coach.briefing(START + 125)["now"]["heart_rate"] is None
    assert b["recent_minutes"][0] == {"minute": 0, "heart_rate": 100, "power_w": 60, "cadence_rpm": 60, "speed_kmh": 15}


def test_beats(ride):
    ride(0, 10, None)
    assert coach.signal(START + 9) == {"active": False}  # a bump isn't a workout
    ride(10, 320, None)
    seen = [coach.signal(START + t) for t in (30, 149, 150, 319)]
    assert [s["beat"] for s in seen] == [1, 1, 2, 3] and all(s["active"] and s["id"] == ID for s in seen)
    assert set(seen[0]) == {"active", "id", "started", "beat", "at"}
    before_saving = coach.signal(START + 319 + 61)
    ride.end(START + 319)
    assert before_saving == coach.signal(START + 319 + 62) == coach.signal(START + 90_000)
    assert (before_saving["active"], before_saving["id"], before_saving["beat"]) == (False, ID, 4)


def test_late_advice_is_refused(ride):
    ride(0, 320, None)
    assert coach.say(ID, 2, "Steady.", START + 290) == "Steady."
    for workout, beat in ((ID, 1), (ID, 4), (ID, 0), ("2-1", 3)):
        with pytest.raises(ValueError, match="Not shown"):
            coach.say(workout, beat, "Steady.", START + 319)
    ride.end(START + 319)
    with pytest.raises(ValueError, match="ended"):
        coach.say(ID, 3, "Steady.", START + 385)
    assert coach.say(ID, 4, "Nice ride.", START + 385)
    assert live.state(live.connect(ride.path), now=START + 390)["coach"] == "Nice ride."
    with pytest.raises(ValueError, match="too long"):
        coach.say(ID, 4, "Nice ride.", START + 319 + coach.CLOSING + 1)


@pytest.mark.parametrize("text", ["Go harder!", "Pick up the pace", "Try to increase your power", "Push yourself", "a bit FASTER now"])
def test_plain_pushing_is_refused(ride, text):
    ride(0, 60, 100)
    with pytest.raises(ValueError, match="harder"):
        say(text, START + 59)


def test_only_one_tool_can_change_something():
    ai = pytest.importorskip("bodyreadout.ai")
    tools = asyncio.run(ai.server.list_tools())
    marked = {t.name: t.annotations.model_dump(by_alias=True, exclude_none=True) for t in tools}
    assert all(a["readOnlyHint"] is True and a["openWorldHint"] is False
               for name, a in marked.items() if name != "show_on_workout_screen")
    marked = {name:a for name,a in marked.items() if not a["readOnlyHint"]}
    assert marked == {"show_on_workout_screen": {"readOnlyHint": False, "destructiveHint": False, "idempotentHint": False, "openWorldHint": False}}


def test_a_subscriber_hears_each_beat_once(monkeypatch):
    anyio = pytest.importorskip("anyio")
    ai = pytest.importorskip("bodyreadout.ai")
    heard, beats = [], iter([1, 1, 2, 2, 3])

    class Session:
        async def send_resource_updated(self, uri):
            heard.append(uri)
    monkeypatch.setattr(ai, "CHECK", 0)
    monkeypatch.setattr(ai, "_subscribed", {ai.WORKOUT: Session()})
    monkeypatch.setattr(ai.coach, "signal", lambda: {"active": True, "beat": next(beats, 3)})

    async def go():
        with anyio.move_on_after(.5):
            await ai.follow_workout()
    anyio.run(go)
    assert heard == [ai.WORKOUT] * 2


def test_the_tool_uses_the_same_names_as_the_signal():
    ai = pytest.importorskip("bodyreadout.ai")
    tool = next(t for t in asyncio.run(ai.server.list_tools()) if t.name == "show_on_workout_screen")
    assert list(tool.model_dump(by_alias=True)["inputSchema"]["properties"]) == ["id", "beat", "message"]


def test_a_refused_line_is_an_error_with_the_reason(ride, monkeypatch):
    """Through a real connection, as an assistant sees it."""
    mcp = pytest.importorskip("mcp")
    from bodyreadout import ai
    ride(0, 60, 100)
    monkeypatch.setattr(coach.time, "time", lambda: START + 59)

    async def go():
        async with mcp.Client(ai.server) as client:
            return [await client.call_tool("show_on_workout_screen", {"id": ID, "beat": 1, "message": m}) for m in ("Go harder", "Steady.")]
    refused, shown = asyncio.run(go())
    assert refused.is_error and refused.content[0].text.startswith("Not shown: suggestions")
    assert not shown.is_error and shown.content[0].text == "Shown: Steady."


def test_the_coach_is_quiet_during_a_pause(ride):
    ride(0, 140, 100)  # stops 10 seconds before the second beat
    moving = coach.signal(START + 139)
    assert coach.briefing(START + 139)["paused"] is False
    paused = [coach.signal(START + t) for t in range(140, 199)]
    assert all(s == moving for s in paused) and moving["active"] and moving["beat"] == 1
    assert coach.briefing(START + 160)["paused"] is True
    for t in (150, 198):  # a line that was being written when it stopped
        assert live.state(live.connect(ride.path), now=START + t)["live"]["saves_in"] is not None
        with pytest.raises(ValueError, match="paused"):
            coach.say(ID, 1, "Steady.", START + t)
    assert shown(ride, 198) is None


def test_beats_go_on_after_a_pause_and_never_repeat(ride):
    beats = []
    for t in range(0, 460):
        if t < 140 or t >= 190:
            ride(t, t + 1, 100)
        if t >= 30:
            beats.append(coach.signal(START + t)["beat"])
        if t == 195:
            with pytest.raises(ValueError, match="too late"):
                coach.say(ID, 1, "Steady.", START + t)
            assert coach.say(ID, 2, "Welcome back.", START + t)
    assert beats == sorted(beats) and set(beats) == {1, 2, 3, 4}
    assert set(beats[:160]) == {1}  # until it moves again


def test_the_end_is_a_new_beat_even_if_the_pause_crossed_one(ride):
    ride(0, 140, 100)
    before = max(coach.signal(START + t)["beat"] for t in range(30, 199))
    ride.end(START + 139)
    after = coach.signal(START + 205)
    assert (after["active"], after["beat"]) == (False, before + 1)
    assert coach.say(ID, after["beat"], "Nice ride.", START + 205) == "Nice ride."


def test_the_trackers_own_warning_does_not_wait_for_a_beat(ride):
    ride(0, 360, 100)
    ride(360, 420, 118)
    assert shown(ride, 425) == coach.EASE_OFF
