"""Generated O2Ring S sessions only. No Bluetooth or private history needed."""
import base64
import json
from pathlib import Path
import subprocess
import sys

import pytest

import phone_receiver
from bodyreadout import ring, night


def recording(seconds):
    blob = bytearray(10 + seconds * 3 + 48)
    blob[:2] = bytes((1, 3))
    for i in range(seconds):
        blob[10+3*i:13+3*i] = bytes((95 + i % 2, 60 + 2*(i % 2), int(i == 0)))
    blob[-44:-40] = ring.MARK
    blob[-36:-34] = (seconds & 65535).to_bytes(2, "little")
    return bytes(blob)


def packet(data):
    return dict(kind="o2ring-s-v1", name="20250204010000.bin", binary=base64.b64encode(data).decode())


def test_receive_and_compare(tmp_path):
    data = recording(70001)
    item = packet(data)
    for _ in range(2):
        phone_receiver.save(tmp_path, item)
    t = ring.parse(data, item["name"])["start"]
    result = night._ring(tmp_path, t, t+70001)
    assert result["average"] == 95.5 and result["lowest"] == 95
    assert not (tmp_path / "oxygen").exists()
    with pytest.raises(ValueError, match="Conflicting"):
        phone_receiver.save(tmp_path, packet(recording(610)))
    assert (tmp_path / "ring" / item["name"]).read_bytes() == data


def test_bad_transfers(tmp_path):
    data = recording(42)
    item = packet(data)
    for bad in (item | {"name": "../" + item["name"]}, item | {"name": "20250231010000.bin"},
                item | {"binary": "!"}, item | {"binary": None}, item | {"extra": 1},
                packet(data[:-1]), packet(data[:-48]+bytes(48)), packet(bytes(1024*1024+1))):
        with pytest.raises(ValueError):
            phone_receiver.save(tmp_path, bad)
    assert not (tmp_path / "ring").exists()


def test_phone_only_history(tmp_path):
    here = Path(__file__).resolve().parent
    subprocess.run([sys.executable, "-c", """
import sys, json
sys.path[:0] = sys.argv[1:3]
import phone_host
phone_host.start(sys.argv[3])
assert json.loads(phone_host.recent_ring()) == []
data = json.load(sys.stdin)
for index in range(1,10):
    data["name"] = f"2025020{index}010000.bin"
    phone_host.save(json.dumps(data))
    phone_host.save(json.dumps(data))
rows = json.loads(phone_host.recent_ring())
assert len(rows) == 7
assert rows[0] == dict(stamp="20250209010000", seconds=601, usable=600, average=95.5, lowest=95, pulse=61)
assert rows[-1]["stamp"] == "20250203010000"
""", str(here/"night-phone/app/src/main/python"), str(here), str(tmp_path)],
                   input=json.dumps(packet(recording(601))), text=True, check=True, timeout=25)


def test_live_ring_snapshot_boundaries_and_retries(tmp_path):
    from phone_receiver import store_ring_sample as put
    base = 1800000000000
    end = base + ring.BLOCK_MS
    put(tmp_path, end-1, 98, None)
    put(tmp_path, base, None, 72)
    put(tmp_path, end, 96, 67)
    put(tmp_path, base, None, 72)
    assert ring.phone_block(tmp_path, base) == [[base, None, 72], [end-1, 98, None]]
    with pytest.raises(ValueError):
        put(tmp_path, base, 93, 73)
    for o, p in [(None, None), (0, 72), (101, None), (96, 0), (96, 221), (95, True)]:
        with pytest.raises(ValueError):
            put(tmp_path, base+2, o, p)
    day = ring.phone_hours(tmp_path, base, end)
    assert day == dict(hours=[dict(hour=base, first=base, last=end-1, count=2, usable=1,
                                    phone_seconds=2, recovered_seconds=0, supplemented_seconds=0,
                                    average=98.0, lowest=98, pulse=72)], damaged=0, conflicts=0)
    assert ring.phone_hours(tmp_path, end, end+1)["hours"][0]["count"] == 1
    assert not ring.files(tmp_path/"ring")


def test_live_ring_crash_and_invalid_blocks(tmp_path, monkeypatch):
    import night_bridge
    from phone_receiver import store_ring_sample as put
    base = 1800000000000
    put(tmp_path, base, 99, 65)
    def fail(*_):
        raise OSError("Simulated failure")
    with monkeypatch.context() as m:
        m.setattr(night_bridge.os, "replace", fail)
        with pytest.raises(OSError):
            put(tmp_path, base+1000, 97, 66)
    assert ring.phone_block(tmp_path, base) == [[base, 99, 65]]
    folder = tmp_path / "health" / "ring-live"
    broken = folder / f"{base+ring.BLOCK_MS}.json"
    broken.write_bytes(b"{")
    assert ring.phone_hours(tmp_path, base, base+3600000)["damaged"] == 1
    assert ring.phone_hours(tmp_path, base, base+3600000)["hours"][0]["count"] == 1
    with pytest.raises(ValueError):
        put(tmp_path, base+ring.BLOCK_MS, 97, 66)
    assert broken.read_bytes() == b"{"


def test_live_ring_restart_and_history_backup(tmp_path):
    here = Path(__file__).resolve().parent
    setup = """
import sys, json
sys.path[:0] = sys.argv[1:3]
import phone_host as h
h.start(sys.argv[3])
base = 1800000000000
"""
    def run(code):
        subprocess.run([sys.executable, "-B", "-c", setup + code,
                        str(here/"night-phone/app/src/main/python"), str(here), str(tmp_path)],
                       check=True, timeout=30)
    run("""
for hour in range(24):
    h.ring_sample(str(base + hour*3600000), "96", "")
assert len(json.loads(h.ring_day(str(base),str(base+86400000)))["hours"]) == 24
""")
    run("""
import io, phone_archive, secrets
from bodyreadout import ring
h.ring_sample(str(base+123), "", "74")
assert ring.phone_block(h.home,base)==[[base,96,None],[base+123,None,74]]
assert json.loads(h.recent_ring()) == []
s = io.BytesIO()
pw=secrets.token_urlsafe(24)
phone_archive.export(h.home,h.db,s,pw)
s.seek(0)
target = h.root.parent / 'restored'
phone_archive.restore(s,pw,target)
assert ring.phone_hours(target/'health',base,base+86400000)==ring.phone_hours(h.home,base,base+86400000)
(h.root.parent/'return-paused').touch()
try: h.ring_sample(str(base+456),"96","72")
except ValueError: pass
else: raise AssertionError('Paused history accepted a sample')
""")


def test_live_ring_separate_from_final_recording(tmp_path):
    data = recording(600)
    item = packet(data)
    t = ring.parse(data, item["name"])["start"]
    phone_receiver.store_ring_sample(tmp_path, int(t*1000)+5000, 90, 71)
    phone_receiver.save(tmp_path, item)
    phone_receiver.save(tmp_path, item)
    result = night._ring(tmp_path, t, t+600)
    assert len(result["recordings"]) == 1
    assert result["usable_seconds"] == 599 and result["lowest"] == 95
    assert ring.phone_hours(tmp_path, int(t*1000), int(t*1000)+600000)["hours"][0]["lowest"] == 90


def test_hourly_recovery_after_late_sync(tmp_path):
    data = recording(6)
    item = packet(data)
    start = int(ring.parse(data, item["name"])["start"] * 1000)
    # The first file second is flagged. Two Bluetooth replies in the next
    # second share its weight. Only the missing pulse may come from the file.
    for offset, oxygen, pulse in [(1100, 97, None), (1500, 99, None), (4550, 94, 72)]:
        phone_receiver.store_ring_sample(tmp_path, start + offset, oxygen, pulse)
    end = start + 5000
    original = ring.phone_window(tmp_path, start, end)
    before = ring.phone_hours(tmp_path, start, end)["hours"][0]
    assert (before["count"], before["average"], before["pulse"]) == (2, 96, 72)
    for _ in range(2):
        phone_receiver.save(tmp_path, item)
        report = ring.phone_hours(tmp_path, start, end)
        assert report["damaged"] == report["conflicts"] == 0
        hour, = report["hours"]
        assert hour == dict(hour=start, first=start+1000, last=start+4550, count=4,
                            phone_seconds=2, recovered_seconds=2, supplemented_seconds=1,
                            usable=4, average=95.8, lowest=94, pulse=64)
        assert ring.phone_window(tmp_path, start, end) == original
        assert (tmp_path/"ring"/item["name"]).read_bytes() == data
    phone_receiver.store_ring_sample(tmp_path, start+2200, 100, 80)
    updated, = ring.phone_hours(tmp_path, start, end)["hours"]
    assert (updated["count"], updated["recovered_seconds"], updated["pulse"]) == (4, 1, 69)


def test_hourly_recovery_midnight_conflict_and_damage(tmp_path):
    data = recording(6)
    item = packet(data) | {"name":"20250203235958.bin"}
    midnight = int(ring.parse(data, item["name"])["start"]*1000)+2000
    phone_receiver.save(tmp_path, item)
    preceding = ring.phone_hours(tmp_path, midnight-3600000, midnight)
    assert preceding["hours"][0]["recovered_seconds"] == 1
    after = ring.phone_hours(tmp_path, midnight, midnight+3600000)
    assert after["hours"][0]["recovered_seconds"] == 4
    # A second recording agrees on oxygen but disagrees on pulse for one second.
    overlap = bytearray(recording(3))
    overlap[14] = 99
    phone_receiver.save(tmp_path, packet(overlap) | {"name":"20250204000000.bin"})
    (tmp_path/"ring"/"20250204000003.bin").write_bytes(b"broken")
    result = ring.phone_hours(tmp_path, midnight, midnight+3600000)
    assert result["damaged"] == 1 and result["conflicts"] == 1
    row, = result["hours"]
    assert row["phone_seconds"] == 0 and row["count"] == row["usable"] == 4
    assert row["pulse"] == 60.7 and row["average"] == 95.5


def test_hourly_recovery_skips_ambiguous_file_clock(tmp_path, monkeypatch):
    import time
    if not hasattr(time, "tzset"):
        pytest.skip("local timezone not configurable")
    try:
        with monkeypatch.context() as m:
            m.setenv("TZ", "America/New_York")
            time.tzset()
            data = recording(4)
            item = packet(data) | {"name":"20251102013000.bin"}
            phone_receiver.save(tmp_path, item)
            t = int(ring.parse(data, item["name"])["start"]*1000)
            phone_receiver.store_ring_sample(tmp_path, t+500, 99, 73)
            report = ring.phone_hours(tmp_path, t-3600000, t+7200000)
            assert report["damaged"] == 1
            row, = report["hours"]
            assert row["phone_seconds"] == 1 and row["recovered_seconds"] == 0
    finally:
        time.tzset()


def test_gap_report_deduplicates_and_counts_partial_recovery(tmp_path):
    data = bytearray(recording(16))
    data[10+3*2] = 0  # pulse alone is recoverable
    data[10+3*12+2] = 1  # flagged pair cannot fill a gap
    item = packet(data)
    start = int(ring.parse(data, item["name"])["start"]*1000)
    end = start + 16000
    for offset in (0, 500, 8000, 15000, 16000):
        phone_receiver.store_ring_sample(tmp_path, start+offset, 97, None)
    before = ring.coverage(tmp_path, start, end)
    assert before["phone_gap_seconds"] == before["still_missing_seconds"] == 13
    for _ in range(2):
        phone_receiver.save(tmp_path, item)
        report = ring.coverage(tmp_path, start, end)
        assert report["phone_seconds"] == 3 and report["seconds"] == 16
        assert report["phone_gap_seconds"] == 13 and report["recovered_seconds"] == 12
        assert report["both_metrics_recovered_seconds"] == 11
        assert report["still_missing_seconds"] == 1 and report["gap_count"] == 2
        assert report["gaps"] == [
            dict(start=ring.local(start/1000+1), seconds=7, recovered_seconds=7, both_metrics_recovered_seconds=6),
            dict(start=ring.local(start/1000+9), seconds=6, recovered_seconds=5, both_metrics_recovered_seconds=5)]
        hour, = ring.phone_hours(tmp_path, start, end)["hours"]
        assert hour["recovered_seconds"] == report["recovered_seconds"]
        assert not report["unreadable_files"] and not report["conflicting_values"]


def test_saved_recording_phone_review(tmp_path):
    here = Path(__file__).parent
    blob = bytearray(recording(90))
    blob[100:106] = bytes([85, 65, 128, 87, 65, 4])
    blob[-13] = 85
    blob[-9] = 2
    subprocess.run([sys.executable, "-B", "-c", """
import sys, json
sys.path[:0] = sys.argv[1:3]
import phone_host
phone_host.start(sys.argv[3])
data = json.load(sys.stdin)
phone_host.save(json.dumps(data))
stamp = json.loads(phone_host.recent_ring())[0]["stamp"]
page = json.loads(phone_host.review_ring(stamp, "0"))
assert page["next_offset"] is None
assert "85% at 01:00:30" in page["text"] and "01:00:32" in page["text"]
assert "Movement 1 s" in page["text"] and "Oxygen reminder 1 s" in page["text"]
assert "Strict filter excluded 2 low seconds" in page["text"]
""", str(here/"night-phone/app/src/main/python"), str(here), str(tmp_path)],
                   input=json.dumps(packet(blob)), text=True, check=True, timeout=25)
