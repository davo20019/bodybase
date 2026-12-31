"""Event windows use generated fixtures only."""
import asyncio
from datetime import datetime
import gzip
import json
import sqlite3
import time
import uuid

import pytest

from bodyreadout import cardiac, queries, watch
from test_ring import recording

T = 1800000000000


@pytest.fixture(autouse=True)
def history(tmp_path, monkeypatch):
    monkeypatch.setattr(watch, "FOLDER", tmp_path/"sessions")
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path))
    for name in ("pressure", "sound/session", "health", "oxygen", "ring"):
        (tmp_path/name).mkdir(parents=True)


def watch_file(body):
    key = str(uuid.uuid4())
    folder = watch.FOLDER/key
    folder.mkdir(parents=True)
    meta = dict(format=1, epoch_ms=T, session=key, mode="night",
                sensors=[dict(id=n) for n in (91000, 21, 91002, 1)])
    (folder/"0000000.gz").write_bytes(gzip.compress((json.dumps(meta)+"\n"+body).encode()))
    return key


def test_batch_overlap_filter_and_ordinal_gaps():
    key = watch_file("0 -4 0 7900\n0 0 1 70 4 870 0 880 -1 890 0 0 0\n"
                     "9000000000 0 -1 70 1 800 0\n10000000000 0 1 70 1 870 0\n"
                     "6000000000 0 1 70 2 800 0\n")
    r = queries.heartbeat_intervals(key, 5, 5)
    assert r["intervals"] == [[0,7900,"batch",0,4,870],[0,7900,"batch",2,4,890]]
    assert (r["invalid_rows"], r["rejected"]) == (1, 3)
    assert queries.heartbeat_intervals(key, 8, 3)["intervals"] == [[10000,None,"report",0,1,870]]
    for args in [("../bad",), (key,-1), (key,0,0), (key,1,3601), (key,1,3,-2)]:
        with pytest.raises(ValueError):
            queries.heartbeat_intervals(*args)


def test_large_unknown_span_and_damaged_part():
    key = watch_file("0 0 1 60 601"+" 1000 0"*601+"\n")
    (watch.FOLDER/key/"0000002.gz").write_bytes(b"broken")
    page = queries.heartbeat_intervals(key)
    assert page["next_offset"] == 600 and page["missing_parts"] == page["damaged_parts"] == 1
    assert queries.heartbeat_intervals(key, offset=600)["intervals"] == [[0,None,"unknown_span",600,601,1000]]


def test_cuff_individual_flags(tmp_path, monkeypatch):
    monkeypatch.setattr(time, "time_ns", lambda: (T+300000)*1000000)
    for i, flag in enumerate((True,False,None)):
        row = dict(kind="pressure-v1", at=T+i*60000, pulse=None, systolic=120,
                   diastolic=75, irregular=flag, source="test", note="omit")
        (tmp_path/"pressure"/f"{i}.json").write_text(json.dumps(row))
    result = queries.pressure_readings()
    assert [r["irregular"] for r in result["readings"]] == [None,False,True]
    assert "omit" not in json.dumps(result)
    assert result["readings"][-1]["at"] == cardiac.stamp(T)
    assert queries.pressure_readings(offset=1)["total"] == 3


def test_snoring_and_stages(tmp_path):
    frames = [[T+i*975, s,0,0] if s else [T+i*975] for i,s in enumerate([5000,9000,None,8000,4999,7000])]
    (tmp_path/"sound/session/1.json").write_text(json.dumps(dict(frames=frames)))
    records = [[T-100,"REM",T+1000],[T+1000,"awake",T+9000]]
    (tmp_path/"health/1-stage.json").write_text(json.dumps(dict(records=records)))
    bounds = (cardiac.stamp(T+100), cardiac.stamp(T+5200))
    r = queries.snoring_events(*bounds)
    assert r["scored_frames"] == 5 and r["total"] == 3
    assert r["events"][0]["confidence"] == .7 and r["events"][0]["start"] == bounds[0]
    assert r["events"][0]["end"] == cardiac.stamp(T+1950)
    assert r["events"][-1]["end"] == bounds[1]
    stages = queries.sleep_stages(*bounds)
    assert stages["awake_segments"] == 1
    assert stages["stages"][0] == dict(start=cardiac.stamp(T-100), end=cardiac.stamp(T+1000), stage="rem")
    for reader in (queries.sleep_stages, queries.snoring_events):
        for args in (bounds[::-1], ("2026-11-01T01:00:00", bounds[1]), (bounds[0], cardiac.stamp(T+49*3600000))):
            with pytest.raises(ValueError):
                reader(*args)


def test_context_desktop_and_mirror(tmp_path):
    ai = pytest.importorskip("bodyreadout.ai")
    key = watch_file("0 1 2 60\n0 0 1 60 1 1000 0\n0 2 0 0 0 0\n0 3 1 1 0 0\n100000000 3 1 3 0 0\n")
    start = datetime.fromtimestamp(T/1000).strftime("%Y%m%d%H%M%S")
    (tmp_path/"ring"/f"{start}.bin").write_bytes(recording([(89,60,0),(88,61,2),(95,62,0)]))
    (tmp_path/"health/1-oxygen-series.json").write_text(json.dumps(dict(records=[[T-5000,T+5000,95,88,98]])))
    with sqlite3.connect(tmp_path/"workouts.db") as db:
        db.executescript("CREATE TABLE workouts(id,kind,started_at,ended_at); CREATE TABLE samples(workout_id,t,heart_rate);"
                         "INSERT INTO workouts VALUES(1,'bike',1799999990,1800000001);"
                         "INSERT INTO samples VALUES(1,1800000000,62);")
    at = datetime.fromtimestamp(T/1000).astimezone().isoformat()
    args = dict(at=at, radius_seconds=2)
    for server in (ai.server, ai.mirror_server()):
        result = asyncio.run(server.call_tool("cardiac_event_context",args)).structured_content
        assert not result["unavailable"]
        signals = result["signals"]
        assert signals["watch"][0]["recording_id"] == key
        assert signals["watch"][0]["motion"] == [[0,1.0]]
        assert signals["watch"][0]["raw_streams"][0]["samples"] == 1
        assert signals["exercise"]["sessions"][0]["pulse"] == [[cardiac.stamp(T),62]]
        assert signals["ring"]["recordings"][0]["samples"] == [[89,60,0],[None,None,2]]
        assert signals["samsung_oxygen"]["intervals"][0]["min_pct"] == 88
    reader, = cardiac.context_tools({"sleep_stages":None, "compare_nights":None})
    result = reader(**args)["signals"]
    assert set(result) == {"sleep", "ring", "samsung_oxygen"}
    assert result["ring"]["drops_below_90"][0]["seconds"] == 1
    assert "samples" not in result["ring"]


def _cuff(home, at=T, flag=True):
    row = dict(kind="pressure-v1", at=at, pulse=69, systolic=112, diastolic=65, irregular=flag)
    (home/"pressure"/f"{at}.json").write_text(json.dumps(row))


def _live(home, rows):
    folder = home / "health" / "ring-live"
    folder.mkdir(exist_ok=True)
    for start in {at-at%300000 for at, _, _ in rows}:
        part = [r for r in rows if start <= r[0] < start+300000]
        doc = dict(kind="o2ring-live-v1", start=start, end=part[-1][0]+1, records=part)
        (folder/f"{start}.json").write_text(json.dumps(doc))


def test_cuff_comparison_individual_flags_and_bounds(tmp_path, monkeypatch):
    monkeypatch.setattr(time,"time_ns",lambda:(T+300000)*1000000)
    for delta, flag in [(2000,None),(1000,False),(0,True),(-40000,True)]:
        _cuff(tmp_path, T+delta, flag)
    _live(tmp_path, [[T+offset,oxygen,pulse] for offset,oxygen,pulse in [
        (-90001,87,99),(-90000,96,60),(-30001,98,70),(-30000,97,72),
        (29999,99,74),(30000,96,None),(89999,None,66),(90000,88,92)]])
    r = cardiac.cuff_ring_comparison()
    assert r["total"] == 2 and r["next_offset"] == 1
    assert r["cuff"]["at"] == cardiac.stamp(T)
    assert cardiac.cuff_ring_comparison(1)["cuff"]["at"] == cardiac.stamp(T-40000)
    assert cardiac.cuff_ring_comparison(2)["cuff"] is None
    before, near, after = r["windows"]
    assert [w["phase"] for w in r["windows"]] == ["before","near","after"]
    assert before["pulse_bpm"]["average"] == 65
    assert near["pulse_bpm"]["average"] == 73
    assert after["pulse_bpm"]["seconds"] == after["spo2_pct"]["seconds"] == 1
    assert after["spo2_pct"]["low"] == 96 and after["pulse_bpm"]["low"] == 66
    assert all(w["state"]=="elapsed" for w in r["windows"])
    for bad in [-1,True,1.5]:
        with pytest.raises(ValueError):
            cardiac.cuff_ring_comparison(bad)


def test_cuff_comparison_refresh_after_and_late_file(tmp_path,monkeypatch):
    _cuff(tmp_path)
    _live(tmp_path,[[T,96,None],[T+500,98,None],[T+1000,99,62],[T+41000,95,67]])
    monkeypatch.setattr(time,"time_ns",lambda:(T+1500)*1000000)
    a,b,c = cardiac.cuff_ring_comparison()["windows"]
    assert [w["state"] for w in (a,b,c)] == ["elapsed","collecting","pending"]
    assert a["pulse_bpm"]["average"] is None and c["spo2_pct"]["low"] is None
    assert b["spo2_pct"]["average"] == 98 and b["spo2_pct"]["seconds"] == 2
    start = datetime.fromtimestamp(T/1000).strftime("%Y%m%d%H%M%S")
    (tmp_path/"ring"/f"{start}.bin").write_bytes(recording([
        (80,72,0),(81,202,0),(100,110,2),(94,64,0)]))
    monkeypatch.setattr(time,"time_ns",lambda:(T+100000)*1000000)
    a,b,c = cardiac.cuff_ring_comparison()["windows"]
    assert b["pulse_bpm"] == dict(seconds=3, phone_seconds=1, file_seconds=2,
                                   average=66.0, low=62, high=72)
    assert b["spo2_pct"] == dict(seconds=3, phone_seconds=2, file_seconds=1,
                                  average=96.7, low=94, high=99)
    assert c["spo2_pct"]["average"] == 95 and c["state"] == "elapsed"


def test_cuff_comparison_damaged_and_missing(tmp_path,monkeypatch):
    monkeypatch.setattr(time,"time_ns",lambda:(T+150000)*1000000)
    _cuff(tmp_path,T+1000,False)
    assert cardiac.cuff_ring_comparison()["total"] == 0
    _cuff(tmp_path)
    _live(tmp_path,[[T-60000,98,70]])
    (tmp_path/"health"/"ring-live"/f"{T}.json").write_text("broken")
    r = cardiac.cuff_ring_comparison()
    assert r["unreadable_ring_files"] == 1
    assert r["windows"][0]["pulse_bpm"]["average"] == 70
    assert all(w["pulse_bpm"]["seconds"]==0 for w in r["windows"][1:])
    assert all(w["spo2_pct"]["average"] is None for w in r["windows"][1:])


def test_comparison_report_on_desktop_and_mirror(tmp_path, monkeypatch):
    ai = pytest.importorskip("bodyreadout.ai")
    monkeypatch.setattr(time, "time_ns", lambda:(T+200000)*1000000)
    _cuff(tmp_path)
    _live(tmp_path, [[T+450,99,74]])
    for server in (ai.server, ai.mirror_server()):
        answer = asyncio.run(server.call_tool("cuff_ring_comparison", {"offset":0}))
        assert answer.structured_content == cardiac.cuff_ring_comparison()
        assert answer.structured_content["windows"][1]["pulse_bpm"]["average"] == 74
