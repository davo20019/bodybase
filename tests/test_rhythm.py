"""Synthetic watch sessions exercise the same read-only reports on desktop and mirror."""

import asyncio
import gzip
import json
import time
import uuid
from datetime import datetime

import pytest

from bodyreadout import cardiac, rhythm, watch

T = int(datetime(2025, 5, 4, 12).timestamp()) * 1000
VARIED = [800, 1200] * 10


@pytest.fixture(autouse=True)
def history(monkeypatch, tmp_path):
    monkeypatch.setattr(watch, "FOLDER", tmp_path / "sessions")
    monkeypatch.setattr(time, "time_ns", lambda: (T + 1000000) * 1000000)
    (tmp_path / "pressure").mkdir()
    rhythm._scan.cache_clear()


def save(lines, at=T, folder=None, part=0):
    folder = folder or watch.FOLDER / str(uuid.uuid4())
    folder.mkdir(parents=True, exist_ok=True)
    meta = dict(
        session=folder.name,
        epoch_ms=at,
        format=1,
        mode="night",
        sensors=[dict(id=n) for n in (91000, 1, 34, 91002)],
    )
    content = json.dumps(meta) + "\n" + "".join(f"{ms * 1000000} {data}\n" for ms, data in lines)
    (folder / f"{part:07}.gz").write_bytes(gzip.compress(content.encode()))
    return folder


def batch(values=VARIED, motion=False):
    pairs = " ".join(f"{v} 0" for v in values)
    return [(0, "-4 0 19000"), (0, f"0 1 60 {len(values)} {pairs}")] + [
        (i * 1000, f"1 3 0 0 {10 if not motion or i % 2 else 5}") for i in range(20)
    ]


def test_batch_motion_contact_and_coverage():
    save(batch())
    save(batch([1000] * 20))
    save(batch(motion=True))
    save(batch() + [(5000, "2 1 0")])
    save(batch()[:2])
    save(batch()[1:])
    save(batch(), T - 86400000)
    result = rhythm.rhythm_summary(1)
    assert result["assessed"] == 2 and result["review_pct"] == 50
    assert result["excluded"] == dict(motion=1, off_wrist=1, missing_motion=1, uncertain_timing=1)
    assert result["assessed_report_seconds"] == 38
    assert len(rhythm.rhythm_trends(2)["days"]) == 2
    (event,) = rhythm.rhythm_events(1)["events"]
    assert event["end"] == cardiac.stamp(T + 19000)
    assert event["pairs"] == event["large_changes"] == 19


def test_invalid_and_missing_reports_never_bridge_changes():
    assert rhythm.rhythm_summary()["review_pct"] is None
    row = rhythm._window(0, 14000, "reports", [800] * 7 + [None] + [1200] * 7, {0: 0, 1: 0}, [])
    assert row["large_changes"] == 0 and row["pairs"] == 12
    save([(i * 1000, f"0 1 60 1 {v} 0") for i, v in enumerate(VARIED) if i < 7 or i >= 12] + batch()[2:])
    assert rhythm.rhythm_events()["total"] == 0
    assert rhythm.rhythm_summary()["excluded"] == {"insufficient_intervals": 2}


def test_recording_refresh_contact_and_duplicate_handling():
    lines = [(0, "3 0 1.1 255 0"), (1, "3 0 1.2 -1 -1"), (20, "3 0 1.2 0 0"), (60, "3 0 1.2 2 5")]
    folder = save(lines)
    (capture,) = rhythm.ecg_recordings()["recordings"]
    assert (capture["contact_packets"], capture["other_packets"], capture["sequence_breaks"]) == (2, 1, 1)
    assert capture["samples"] == 4
    save([(80, "3 0 1 3 0")], folder=folder, part=1)
    assert rhythm.ecg_recordings()["recordings"][0]["samples"] == 5
    save(batch() + batch()[:2])
    result = rhythm.rhythm_events()
    assert result["total"] == 1 and result["issues"]["duplicate_reports"] == 1


def test_scope_and_temporal_join(tmp_path):
    save(batch())
    save([(12000, "3 0 1 1 0")])
    for i, flag in enumerate((True, False, None)):
        (tmp_path / "pressure" / f"{i}.json").write_text(
            json.dumps(
                dict(
                    kind="pressure-v1", at=T + 12000 + i * 1000, systolic=117, diastolic=70, irregular=flag
                )
            )
        )
    assert rhythm.tools({"watch_raw": None}) == ()
    readers = dict.fromkeys(cardiac.SOURCES["watch"][0])
    query = rhythm.tools(readers)[-1]
    with pytest.raises(ValueError):
        query("cuff")
    assert query()["matches"][0]["signals"] == {}
    readers["pressure_readings"] = None
    query = rhythm.tools(readers)[-1]
    (match,) = query("cuff", radius_seconds=1)["matches"]
    assert match["ecg_count"] == match["intervals"]["review_windows"] == 1
    assert set(match["signals"]) == {"pressure"}
    assert query("variation")["matches"][0]["signals"]["pressure"]["total"] == 3
    for kwargs in (
        dict(days=91),
        dict(days=0),
        dict(offset=-1),
        dict(radius_seconds=301),
        dict(source="invalid"),
    ):
        with pytest.raises(ValueError):
            query(**kwargs)


def test_mcp_both_desktops():
    ai = pytest.importorskip("bodyreadout.ai")
    save(batch())
    for server in (ai.server, ai.mirror_server()):
        for name in (
            "rhythm_events",
            "rhythm_summary",
            "rhythm_trends",
            "rhythm_correlations",
            "ecg_recordings",
        ):
            data = asyncio.run(server.call_tool(name, {})).structured_content
            assert data and data["note"] == rhythm.NOTE


def test_correlation_raw_vs_summary_ring_scope(tmp_path):
    from test_ring import recording

    save([(0, "3 0 1 0 0")])
    (tmp_path / "ring").mkdir()
    name = datetime.fromtimestamp(T / 1000).strftime("%Y%m%d%H%M%S")
    (tmp_path / "ring" / (name + ".bin")).write_bytes(recording([(96, 60, 0), (82, 62, 1)]))
    viewers = dict.fromkeys(cardiac.SOURCES["watch"][0] | {"compare_nights"})

    def ring():
        return rhythm.tools(viewers)[-1]()["matches"][0]["signals"]["ring"]

    assert ring()["overlapping_recordings"] == 1
    assert "min_spo2_pct" not in ring()
    viewers.update(ring_recordings=None, ring_raw=None)
    assert ring()["min_spo2_pct"] == 96 and ring()["valid_spo2_samples"] == 1


def test_report_gap_pages_and_damaged_part():
    folder = save(batch())
    (folder / "0000002.gz").write_bytes(b"broken")
    assert rhythm.rhythm_summary()["issues"] == {"missing_parts": 1, "damaged_parts": 1}
    for _ in range(25):
        save(batch())
    assert rhythm.rhythm_events()["next_offset"] == 25
    assert len(rhythm.rhythm_events(offset=25)["events"]) == 1
    reports = {i * 1000: [1000] for i in range(20)}
    reports[9000] = None
    assert len(list(rhythm._groups(reports, {}))) == 2
