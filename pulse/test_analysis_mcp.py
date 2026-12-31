"""Use generated events and the same grant and report adapters as the phone."""
import asyncio
from contextlib import nullcontext
import json
import time
from datetime import date, timedelta
from pathlib import Path

import pytest


@pytest.fixture
def mcp(monkeypatch, tmp_path):
    monkeypatch.syspath_prepend(str(Path(__file__).parent / "night-phone/app/src/main/python"))
    import local_mcp
    monkeypatch.setattr(local_mcp.watch, "FOLDER", tmp_path / "sessions")
    return local_mcp


def invoke(grant, name, **arguments):
    return grant.rpc(dict(jsonrpc="2.0", id=1, method="tools/call", params=dict(name=name, arguments=arguments)))


def test_readers_are_scoped_before_execution(mcp, monkeypatch):
    grant = mcp.Grant(["training", "analysis"])
    assert all(mcp.schema(fn)["annotations"]["readOnlyHint"] for fn in grant.tools.values())
    assert "BEDTIME" not in mcp.schema(grant.tools["analyze_daily"])["description"]
    assert "latest_body_weight" not in grant.tools
    assert "pending_meal_count" not in grant.tools
    def never(*args):
        pytest.fail("reader used before permissions and formula validation")
    monkeypatch.setattr(mcp.queries, "list_workouts", never)
    monkeypatch.setattr(mcp.queries, "blood_sugar", never)
    for args in (dict(fields="FASTING"), dict(fields="WORKOUT", steps=["JOIN FASTING"]),
                 dict(fields="WORKOUT", summary="MEAN(FASTING)"),
                 dict(fields="WORKOUT", steps=["FORMULA WORKOUT.__class__"]),
                 dict(fields="WORKOUT", steps=["FILTER WORKOUT ABOVE nan"]),
                 dict(fields="WORKOUT", steps=[["JOIN", "FASTING"]])):
        assert "error" in invoke(grant, "analyze_daily", **args)


def test_no_remote_planner_or_answer_writer(mcp):
    ai = pytest.importorskip("bodyreadout.ai")
    old = {"select_records", "calculate", "local_report"}
    full = mcp.Grant(mcp.GROUPS)
    for tools in (set(full.tools), {t.name for t in asyncio.run(ai.server.list_tools())},
                  {t.name for t in asyncio.run(ai.mirror_server().list_tools())}):
        assert {"list_workouts", "pulse_nights", "phone_use", "analyze_daily"} <= tools
        assert tools.isdisjoint(old)
    assert not mcp.Grant(["training"]).derived
    assert not mcp.Grant(["analysis"]).tools
    assert set(mcp.Grant(["training", "analysis"]).derived) == {"analyze_daily"}
    assert all(query.__name__ not in ai.GUIDE for query in ai.REPORTS)
    # Old allowlists cannot bring the retired tools back after a phone upgrade.
    saved = dict(groups=["training","analysis"], tools=[*old, "analyze_daily", "list_workouts"],
                 resources=[], verifier="generated")
    upgraded = mcp.TrustedGrant(saved["groups"], None, saved)
    assert set(upgraded.tools) == {"analyze_daily", "list_workouts"}
    for name in old:
        assert "error" in invoke(upgraded, name)


def test_editing_preserves_exact_pinned_sources(mcp, tmp_path):
    path = tmp_path / "test"
    saved = dict(groups=["home"], tools=["body_weight"], resources=["bodyreadout://latest/weight"],
                 verifier="generated")
    original = mcp.TrustedGrant(saved["groups"], path, saved)
    assert set(original.tools) == {"body_weight"}
    new, updated = mcp.TrustedGrant.edited(path, saved, ["home", "analysis"], [])
    assert "latest_body_weight" in new.tools and "latest_blood_pressure" not in new.tools
    assert "error" in invoke(new, "analyze_daily", fields="PRESSURE")
    assert "PRESSURE" not in new.tools["analyze_daily"].__doc__
    reduced, _ = mcp.TrustedGrant.edited(path, updated, ["analysis", "usage"], [])
    assert "latest_body_weight" not in reduced.tools
    assert "error" in invoke(reduced, "analyze_daily", fields="WEIGHT")
    assert "SCREEN" in reduced.tools["analyze_daily"].__doc__
    disabled, _ = mcp.TrustedGrant.edited(path, updated, ["home"], [])
    assert set(disabled.tools) == {"body_weight"}


def test_chained_results_ties_and_selected_rows_only(mcp, monkeypatch):
    grant = mcp.Grant(["training", "usage", "analysis"])

    def no_narration(*args, **kwargs):
        pytest.fail("MCP must not invoke Nano's response generator")

    monkeypatch.setattr(mcp.analysis_mcp.daily, "analyze", no_narration)
    monkeypatch.setattr(mcp.analysis_mcp.ask_tools, "answer", no_narration)
    days = [(date.today()-timedelta(days=i)).isoformat() for i in range(4)]
    monkeypatch.setattr(mcp.queries, "list_workouts", lambda _: [
        dict(kind="ride", started=days[i], minutes=value)
        for i,value in enumerate([10, 20, 30, 40])])
    monkeypatch.setattr(mcp.queries, "phone_use", lambda _: dict(by_night=[], by_day=[
        dict(date=days[i], whole_day=i!=3, minutes=value)
        for i,value in enumerate([20, 40, 15, 80])]))
    def run(steps, summary=""):
        result = invoke(grant, "analyze_daily", fields="WORKOUT SCREEN", steps=steps, summary=summary)
        return result["result"]["structuredContent"]
    steps = ["FORMULA SCREEN / WORKOUT", "FORMULA RESULT / MEAN(RESULT)"]
    assert run(steps, "MEDIAN(RESULT)")["value"] == pytest.approx(4/3)
    ranked = run([*steps, "MAX RESULT"])
    assert set(ranked["rows"]) == set(days[:2])
    assert set(ranked) == {"bounds", "sources", "warnings", "count", "rows", "units", "alignment"}
    assert ranked["units"] == {"WORKOUT":"min", "SCREEN":"min", "RESULT":""}
    assert run([], "MEAN")["summary"] == {"WORKOUT":[20], "SCREEN":[25]}
    assert run([], "COUNT")["value"] == 3
    assert run([], "TOTAL")["summary"] == {"WORKOUT":[60], "SCREEN":[75]}
    assert set(run([], "GROUP")["summary"]) == {"weekdays", "weekends"}
    assert list(run([*steps, "MAX RESULT", "EXCLUDE"])["rows"]) == [days[2]]
    assert run(["FILTER SCREEN ABOVE 100"], "MEDIAN(WORKOUT)")["value"] is None
    assert run(["FORMULA WORKOUT / (SCREEN - SCREEN)"])["undefined"]


def test_individual_records_and_desktop_parity(mcp, monkeypatch):
    ai = pytest.importorskip("bodyreadout.ai")
    grant = mcp.Grant(["training","analysis"])
    sessions = [dict(id=i, kind="strength", started_at=time.time()-i, moving_s=duration*60,
                     exercises=[]) for i,duration in enumerate([4, 9, 9])]
    monkeypatch.setattr(mcp.queries, "_db", nullcontext)
    monkeypatch.setattr(mcp.queries.live, "history", lambda db: sessions)
    def raw(name, **args):
        return json.loads(invoke(grant, name, **args)["result"]["content"][0]["text"])
    records = raw("list_workouts", days=7)
    assert [r["minutes"] for r in records] == [4, 9, 9]
    args = dict(fields="WORKOUT", summary="SUM(WORKOUT)")
    phone = raw("analyze_daily", **args)
    assert phone["value"] == sum(row["minutes"] for row in records)
    assert phone["unit"] == "min"
    assert asyncio.run(ai.server.call_tool("analyze_daily", args)).structured_content == phone
    desk = {t.name:t for t in asyncio.run(ai.server.list_tools())}
    for name in grant.derived:
        assert desk[name].annotations.read_only_hint
        assert set(mcp.schema(grant.tools[name])["inputSchema"]["properties"]) == set(desk[name].input_schema["properties"])


def test_ring_readers_are_separate_and_pinned(mcp):
    ai = pytest.importorskip("bodyreadout.ai")
    summaries, raw = mcp.Grant(["sleep"]), mcp.Grant(["raw"])
    assert "ring_recordings" in summaries.tools and "ring_raw" not in summaries.tools
    assert "error" in invoke(summaries, "ring_raw", recording_id="20250201000000")
    assert "ring_raw" in raw.tools and "ring_recordings" not in raw.tools
    assert "error" in invoke(raw, "ring_raw", recording_id="../20250201000000")
    for server in (ai.server, ai.mirror_server()):
        catalog = {t.name:t for t in asyncio.run(server.list_tools())}
        for name in ("ring_recordings", "ring_raw"):
            assert catalog[name].annotations.read_only_hint and not catalog[name].annotations.open_world_hint
    old = dict(groups=["sleep", "raw"], tools=["watch_recordings", "watch_raw"], resources=[], verifier="generated")
    pinned = mcp.TrustedGrant(old["groups"], None, old)
    assert set(pinned.tools) == set(old["tools"])


def test_event_tools_scope_and_pinning(mcp, tmp_path, monkeypatch):
    ai = pytest.importorskip("bodyreadout.ai")
    groups = ["sleep", "raw", "home", "training", "analysis"]
    full = mcp.Grant(groups)
    for server in (ai.server, ai.mirror_server()):
        desktop = {t.name:t for t in asyncio.run(server.list_tools())}
        for name in mcp.EVENT_REPORTS:
            assert desktop[name].annotations.read_only_hint
            schema = mcp.schema(full.tools[name])
            assert schema["annotations"]["readOnlyHint"]
            assert schema["inputSchema"]["properties"].keys() == desktop[name].input_schema["properties"].keys()
    saved = dict(groups=groups, tools=["blood_pressure", "watch_raw", "list_workouts"],
                 resources=[], verifier="generated")
    original = mcp.TrustedGrant(groups, None, saved)
    # This older pairing never approved the recording list. Do not offer derived watch reports.
    assert set(mcp.pending_events(saved)) == {
        "pressure_readings", "heartbeat_intervals", "sleep_stages", "snoring_events", "cardiac_event_context"
    }
    assert "error" in invoke(original, "cardiac_event_context", at="2025-03-01T01:00Z")
    assert set(mcp.Grant(["raw"]).tools).intersection(mcp.EVENT_REPORTS) == {"heartbeat_intervals"}
    assert set(mcp.Grant(["sleep"]).tools).intersection(mcp.EVENT_REPORTS) == {"snoring_events","sleep_stages"}
    assert set(mcp.Grant(["home"]).tools).intersection(mcp.EVENT_REPORTS) == {"pressure_readings"}

    def fail(*args):
        pytest.fail("unapproved source read")
    monkeypatch.setattr(mcp.watch, "recordings", fail)
    monkeypatch.setattr(mcp.queries.night, "_sounds", fail)
    monkeypatch.setattr(mcp.queries.night, "_stages", fail)
    monkeypatch.setattr(mcp.queries.ring, "files", fail)
    saved["tools"].extend(["pressure_readings","cardiac_event_context"])
    pinned = mcp.TrustedGrant(groups, None, saved)
    result = invoke(pinned, "cardiac_event_context", at="2025-03-01T01:00Z")["result"]["structuredContent"]
    assert set(result["signals"]) == {"pressure"} and result["unavailable"] == []
    assert "error" in invoke(pinned, "cardiac_event_context", at="2025-03-01T01:00")
    assert "error" in invoke(pinned, "cardiac_event_context", at="2025-03-01T01:00Z", radius_seconds=301)
    assert "error" in invoke(pinned, "pressure_readings", days=True)
    assert "error" in invoke(pinned, "enable_event_reports", revision="generated")


def test_rhythm_tools_are_read_only_and_do_not_expand_existing_pairings(mcp):
    groups = ["sleep","raw","analysis"]
    current = mcp.Grant(groups)
    names = {"rhythm_events","rhythm_summary","rhythm_trends","rhythm_correlations","ecg_recordings"}
    saved = dict(groups=groups, tools=sorted(set(current.tools)-names), resources=[], verifier="generated")
    pinned = mcp.TrustedGrant(groups, None, saved)
    assert set(mcp.pending_events(saved)) == names
    for name in names:
        assert "error" in invoke(pinned, name)
        assert name not in mcp.Grant(["analysis","sleep"]).tools
        assert name not in mcp.Grant(["analysis","raw"]).tools
        assert "result" in invoke(current, name)
    assert "error" in invoke(current, "rhythm_correlations", source="cuff")
    assert "error" in invoke(current, "rhythm_events", days=True)


def test_ring_coverage_is_counts_only_and_separately_approved(mcp, tmp_path):
    name = "ring_coverage"
    args = dict(start="2025-01-01T12:00:00-05:00", end="2025-01-01T17:01:00Z")
    old = ["oximeter", "raw", "sleep", "analysis", "cuff_ring"]
    assert "error" in invoke(mcp.Grant(old), name, **args)
    assert "error" in invoke(mcp.Grant([name], dict(tools=[], resources=[])), name, **args)
    saved = dict(groups=old, tools=["live_oximeter"], resources=[], verifier="generated")
    grant, updated = mcp.TrustedGrant.edited(tmp_path/"generated", saved, old+[name], [])
    assert set(grant.tools) == {"live_oximeter", name}
    assert mcp.schema(grant.tools[name])["annotations"]["readOnlyHint"]
    result = invoke(grant, name, **args)["result"]
    report = result["structuredContent"]
    assert json.loads(result["content"][0]["text"]) == report
    assert report["seconds"] == report["still_missing_seconds"] == 60
    assert set(report) == {"start","end_exclusive","seconds","phone_seconds","phone_gap_seconds",
                           "recovered_seconds","both_metrics_recovered_seconds","still_missing_seconds",
                           "gap_count","gaps","gaps_truncated","unreadable_files","conflicting_values"}
    assert set(report["gaps"][0]) == {"start","seconds","recovered_seconds","both_metrics_recovered_seconds"}
    for bad in ("2025-01-01T17:00:00", "2025-01-01T17:00:00.123Z", args["end"], "2024-12-24T12:00:00Z"):
        assert "error" in invoke(grant, name, **(args | {"start":bad}))
    revoked, _ = mcp.TrustedGrant.edited(tmp_path/"generated", updated, old, [])
    assert "error" in invoke(revoked, name, **args)


def test_sleep_review_keeps_original_bytes_private(mcp, tmp_path):
    from bodyreadout import ring
    key = "20250201130501"
    folder = tmp_path / "ring"
    folder.mkdir()
    trailer = bytearray(48)
    trailer[4:8] = ring.MARK
    trailer[12] = trailer[39] = 2
    trailer[35] = 83
    blob = bytes([1, 3]) + bytes(8) + bytes([83, 63, 128, 85, 65, 2]) + trailer
    (folder / (key + ".bin")).write_bytes(blob)
    grant = mcp.Grant(["sleep"], dict(tools=["compare_nights"], resources=[]))
    reply = invoke(grant, "compare_nights", recording_id=key)
    text = reply["result"]["content"][0]["text"]
    [page] = json.loads(text)
    assert page["dips"][0]["seconds"] == 2
    assert page["recording"]["reconciliation"]["device_matches_samples"]
    assert "raw_oxygen_byte" not in text and "raw_pulse_byte" not in text
    assert "error" in invoke(grant, "ring_raw", recording_id=key)
    assert "error" in invoke(grant, "compare_nights", recording_id="../" + key)
    assert "error" in invoke(grant, "compare_nights", recording_id=key, offset=-1)


def test_sensor_recordings_and_pinned_access(mcp, tmp_path, monkeypatch):
    import struct
    import phone_host
    monkeypatch.setattr(phone_host, "root", tmp_path/"history")
    folder = tmp_path/"chest-ecg"
    folder.mkdir()
    start = 1750000000000
    pack = struct.pack
    def header(version, hz=130):
        return pack(">IH4siq", 0x45434700+version, 4, b"Demo", hz, start)
    first = pack(">hqq3i", 3, 100000000000000001, start, -1, 0, 2)
    gap = pack(">hqq2i", -2, 1, start+200, -12, 21)
    batch = pack(">hhqHH", -32768, -2, start+210, 512, 1024)
    key = str(start)+".ecg"
    record = folder/key
    record.write_bytes(header(1)+first+gap+b"\0\0")
    for groups in (["raw", "analysis"], ["training"], ["sleep"]):
        assert "error" in invoke(mcp.Grant(groups), "sensor_recordings")
    group = ["cardiac_sensors"]
    assert "error" in invoke(mcp.Grant(group, dict(tools=[],resources=[])), "sensor_recordings")
    grant = mcp.TrustedGrant(group, tmp_path/"grant")
    assert set(grant.tools) == {"sensor_recordings","sensor_ecg","sensor_rr"}
    assert all(mcp.schema(fn)["annotations"]["readOnlyHint"] for fn in grant.tools.values())
    def get(name, **kw):
        return invoke(grant, name, **kw)["result"]["structuredContent"]
    legacy, = get("sensor_recordings")["recordings"]
    assert legacy["signals"] == ["ecg"] and legacy["ecg_gaps"] == 1 and legacy["finished"]
    assert get("sensor_rr", recording_id=key)["data"] == []
    record.write_bytes(header(2)+first+batch+gap+batch+first[:-1])
    page = get("sensor_ecg", recording_id=key, offset=1, limit=3)
    assert page["next_offset"] == 4 and not page["finished"] and page["incomplete_packet"]
    assert [r["microvolts"] for r in page["data"]] == [[0,2],[-12]]
    assert page["data"][0]["frame_end_device_ns"] == "100000000000000001"
    rr = get("sensor_rr", recording_id=key, offset=1, limit=2)
    assert [r["rr_ms"] for r in rr["data"]] == [[1000],[500]]
    assert [r["segment"] for r in rr["data"]] == [1,2] and rr["next_offset"] == 3
    workout = folder/(str(start)+".rr")
    workout.write_bytes(header(2,0)+batch+b"\0\0")
    assert get("sensor_rr", recording_id=workout.name)["signals"] == ["rr"]
    for args in (dict(offset=-1),dict(limit=3901),dict(limit=True)):
        assert "error" in invoke(grant,"sensor_ecg",recording_id=key,**args)
    assert "error" in invoke(grant,"sensor_ecg",recording_id="../"+key)
    link = folder/"1750000000011.ecg"
    link.symlink_to(record)
    assert "error" in invoke(grant,"sensor_ecg",recording_id=link.name)
    record.write_bytes(b"bad")
    assert get("sensor_recordings")["total"] == 2
    assert get("sensor_recordings")["recordings"][-1]["unavailable"]
