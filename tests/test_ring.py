import json

import pytest
from test_watch import ID, part

from bodyreadout import night, ring


def recording(rows, mark=ring.MARK, count=None):
    t = bytearray(48)
    t[4:8], t[12:14], t[34:38], t[39:41] = mark, (len(rows) if count is None else count).to_bytes(2, "little"), bytes([96, 84, 3, 2]), (12).to_bytes(2, "little")
    return bytes.fromhex("01030000000000000400") + b"".join(bytes(r) for r in rows) + bytes(t)


def test_bad_seconds_are_none_not_zero():
    r = ring.parse(recording([(97, 60, 0), (0, 0, 0), (97, 255, 0), (80, 60, 1)]), "20270115080000.bin")
    assert r["rows"] == [(97, 60), (None, None), (97, None), (None, None)]
    assert r["ring_summary"] == {"average": 96, "lowest": 84, "drops_3_points": 3, "drops_4_points": 2, "seconds_below_90": 12}


@pytest.mark.parametrize("blob, name", [(b"", "20270115080000.bin"), (recording([(97, 60, 0)], mark=b"0000"), "20270115080000.bin"),
                                        (recording([(97, 60, 0)], count=9), "20270115080000.bin"), (recording([(97, 60, 0)]), "night.bin")])
def test_unfinished_or_strange_files_are_refused(blob, name):
    with pytest.raises(ValueError):
        ring.parse(blob, name)


def test_ring_joins_the_night(tmp_path, monkeypatch):
    from datetime import datetime
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path / "home"))
    part(tmp_path / "sessions", 0, [f"{t * 1_000_000_000} 0 3 60.0" for t in range(4000)])
    name = datetime.fromtimestamp(1_800_000_000).strftime("%Y%m%d%H%M%S")
    (tmp_path / "ring").mkdir()
    (tmp_path / "ring" / f"{name}.bin").write_bytes(recording([(85 if 1000 <= t < 1030 else 97, 60, 0) for t in range(3900)]))
    (tmp_path / "ring" / "20270101000000.bin").write_bytes(b"broken")
    [n] = night.nights(base=tmp_path / "sessions")
    assert n["ring"]["lowest"] == 85 and [d["seconds"] for d in n["ring"]["drops_below_90"]] == [30]
    assert len(n["ring"]["problems"]) == 1 and json.dumps(n) and "ring: lowest oxygen: 85%" in night.text([n])


def test_ring_independent_of_watch_and_quality_gaps(tmp_path, monkeypatch):
    from datetime import datetime
    from bodyreadout import queries, watch
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path / "home"))
    monkeypatch.setattr(watch, "FOLDER", tmp_path / "sessions")
    assert queries.ring_recordings()["recordings"] == []
    folder = tmp_path / "ring"
    folder.mkdir()
    key = "20250210235000"
    start = datetime.strptime(key, "%Y%m%d%H%M%S").timestamp()
    rows = [(96, 62, 0)] * 4200 + [(89, 80, 0), (88, 83, 0), (81, 99, 4), (87, 255, 0), (90, 67, 0), (86, 74, 0)]
    path = folder / (key + ".bin")
    blob = recording(rows)
    path.write_bytes(blob)
    [item] = queries.ring_recordings()["recordings"]
    assert item["id"] == key and item["seconds"] == len(rows)
    assert item["usable_seconds"] == len(rows)-1 and item["usable_pulse_seconds"] == len(rows)-2
    assert item["seconds_below_90"] == 4 and item["ring_summary"]["seconds_below_90"] == 12
    [alone] = queries.compare_nights()
    assert alone["id"] is None and alone["night_of"] == "2025-02-10"
    assert "O2Ring only" in night.text([alone])
    part(watch.FOLDER, 0, ["0 0 3 61", "3600000000000 -1 0 1 9", "3600000000000 -2 0 1"],
         epoch_ms=int(start * 1000), final=True, interrupted=True)
    [paired] = queries.compare_nights()
    assert paired["id"] == ID and paired["interrupted"] and paired["ring"] == alone["ring"]
    summary = paired["ring"]
    assert summary["seconds_below_90"] == 4 and summary["drop_count_below_90"] == 3
    dips = summary["drops_below_90"]
    assert [(d["start_second"], d["seconds"], d["lowest"]) for d in dips] == [(4200, 2, 88), (4203, 1, 87), (4205, 1, 86)]
    first = dips[0]
    sample = queries.ring_raw(first["recording_id"], first["start_second"], 10)
    assert sample["next_second"] is None
    assert sample["rows"][0]["at"] == first["at"] == ring.local(start+4200)
    assert [(x["spo2_pct"], x["pulse_bpm"], x["flags"]) for x in sample["rows"]] == [
        (89, 80, 0), (88, 83, 0), (None, None, 4), (87, None, 0), (90, 67, 0), (86, 74, 0)]
    assert path.read_bytes() == blob
    assert queries.ring_raw(key, 0, 99999)["next_second"] == 600
    assert queries.ring_raw(key, len(rows))["rows"] == []
    assert night.report(ID)["ring"] == summary


def test_ring_pages_and_invalid_inputs(tmp_path, monkeypatch):
    from bodyreadout import queries, watch
    monkeypatch.setattr(watch, "FOLDER", tmp_path / "sessions")
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path / "home"))
    folder = tmp_path / "ring"
    folder.mkdir()
    key = "20250506030000"
    (folder / (key + ".bin")).write_bytes(recording([(0, 0, 7)]))
    (folder / "20250507010000.bin").write_bytes(b"unfinished")
    bad = queries.ring_recordings(limit=1)
    assert not bad["recordings"] and bad["problems"] and bad["next_offset"] == 1
    good = queries.ring_recordings(limit=1, offset=bad["next_offset"])
    assert good["next_offset"] is None and good["recordings"][0]["id"] == key
    [result] = queries.compare_nights()
    assert result["ring"]["seconds_below_90"] is None and result["ring"]["drop_count_below_90"] is None
    for args in [("../" + key,), (key+".bin",), ("20250507010000",), (key,-1), (key,0,0), (key,True,1)]:
        with pytest.raises(ValueError):
            queries.ring_raw(*args)
    link = folder / "20250505000000.bin"
    link.symlink_to(folder / (key + ".bin"))
    with pytest.raises(ValueError):
        queries.ring_raw(link.stem)


def test_ring_multiple_files_keep_separate_dips_without_double_counting(tmp_path, monkeypatch):
    from bodyreadout import queries, watch
    monkeypatch.setattr(watch, "FOLDER", tmp_path / "sessions")
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path / "home"))
    folder = tmp_path / "ring"
    folder.mkdir()
    for key in ["20250506000000", "20250506000003", "20250507010000"]:
        (folder / (key + ".bin")).write_bytes(recording([(89, 73, 0)] * 4))
    newest, older = queries.compare_nights()
    assert newest["night_of"] == "2025-05-06" and newest["ring"]["seconds_below_90"] == 4
    assert older["ring"]["seconds_below_90"] == 7
    assert [d["seconds"] for d in older["ring"]["drops_below_90"]] == [3, 4]
    assert queries.compare_nights(1) == [newest]


def test_dip_detail_limit_preserves_totals(tmp_path, monkeypatch):
    from bodyreadout import queries, watch
    monkeypatch.setattr(watch, "FOLDER", tmp_path / "sessions")
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path / "home"))
    folder = tmp_path / "ring"
    folder.mkdir()
    (folder / "20250507010000.bin").write_bytes(recording([(89, 73, 0), (92, 75, 0)] * 205))
    [row] = queries.compare_nights()
    summary = row["ring"]
    assert summary["seconds_below_90"] == summary["drop_count_below_90"] == 205
    assert summary["drops_truncated"] and len(summary["drops_below_90"]) == 200


def test_review_ties_alerts_motion_and_gaps(tmp_path, monkeypatch):
    from bodyreadout import queries, watch, ring_review
    monkeypatch.setattr(watch, "FOLDER", tmp_path / "sessions")
    folder = tmp_path / "ring"
    folder.mkdir()
    key = "20250401235958"
    data = [(97, 70, 0), (86, 72, 0), (84, 73, 128), (84, 74, 66),
            (0, 255, 0), (87, 76, 3)] + [(86, 78, 0)] * 8 + [(97, 70, 0)]
    blob = recording(data)
    (folder / (key+".bin")).write_bytes(blob)
    record = ring.read(folder, key)
    start = int(record["start"]*1000)
    (tmp_path / "health").mkdir()
    (tmp_path / "health/demo-stage.json").write_text(json.dumps(dict(records=[
        [start, "deep", start+2000], [start+2000, "light", start+4000]])))
    sound = tmp_path / "sound/day"
    sound.mkdir(parents=True)
    (sound / "sound.json").write_text(json.dumps(dict(frames=[[start+1200, 6000]])))
    [report] = queries.compare_nights(recording_id=key)
    info = report["recording"]
    assert info["filtered"]["lowest"] == 86 and info["filtered"]["seconds_below_90"] == 9
    assert info["unfiltered"]["lowest"] == 84 and info["unfiltered"]["seconds_below_90"] == 12
    diff = info["reconciliation"]
    assert diff["device_matches_samples"] and diff["excluded_low_seconds"] == 3
    assert diff["outside_range_seconds"] == 1 and diff["device_minimum_match_count"] == 2
    assert diff["excluded_low_by_reason"] == dict(motion=1, reminder_only=1, motion_and_reminder=1)
    first, second = report["dips"]
    assert first["lowest_at"] == ring.local(start/1000+2) and first["seconds_at_lowest"] == 2
    assert first["end_exclusive"] == ring.local(start/1000+4)
    assert first["motion_seconds"] == first["oxygen_reminder_seconds"] == first["pulse_reminder_seconds"] == 1
    assert first["pulse"]["during"]["median_bpm"] == 73
    assert first["possible_snoring"] and first["sleep_stages"] == ["deep", "light"]
    assert second["possible_snoring"] is None and second["sleep_stages"] is None
    assert second["cpap"]["timed_events"] is None
    assert "84% at 00:00:00" in ring_review.text(report)
    assert "raw_oxygen_byte" not in json.dumps(report)
    raw = queries.ring_raw(key)["rows"]
    assert raw[2]["spo2_pct"] is None and raw[2]["raw_oxygen_byte"] == 84
    assert raw[3]["motion"] == 4 and raw[3]["pulse_reminder"]
    assert raw[4]["raw_pulse_byte"] == 255 and raw[4]["pulse_bpm"] is None
    assert (folder / (key+".bin")).read_bytes() == blob


def test_review_limits_unknowns_and_unmatched_summary(tmp_path):
    from bodyreadout import ring_review
    folder = tmp_path / "ring"
    folder.mkdir()
    key = "20250402130000"
    path = folder / (key+".bin")
    path.write_bytes(recording([(0, 255, 0)]))
    info = ring_review.review(tmp_path, key)["recording"]
    assert info["reconciliation"]["device_minus_unfiltered_seconds"] is None
    assert not info["reconciliation"]["device_minimum_matches"]
    path.write_bytes(recording([(86, 63, 128), (92, 60, 1)] * 21))
    review = ring_review.review(tmp_path, key)
    assert review["recording"]["filtered"]["lowest"] is None
    assert review["recording"]["reconciliation"]["device_minus_unfiltered_seconds"] == -9
    assert review["next_offset"] == 20 and review["total"] == 21
    last = ring_review.review(tmp_path, key, 20)
    assert last["next_offset"] is None and last["dips"][0]["start_second"] == 40
    assert last["dips"][0]["quality_notes"] and not last["dips"][0]["motion_seconds"]
    with pytest.raises(ValueError):
        ring_review.review(tmp_path, key, -1)
    with pytest.raises(ValueError):
        ring_review.review(tmp_path, "../"+key)


def test_oxyii_marker_channels():
    for byte in range(256):
        decoded = ring.markers(byte)
        assert decoded["motion"] == (byte % 64)*2
        assert decoded["pulse_reminder"] == (byte // 64 % 2 == 1)
        assert decoded["oxygen_reminder"] == (byte >= 128)
