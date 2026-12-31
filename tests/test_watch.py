import gzip
import json

import pytest

from bodyreadout import watch

ID = "0f5a1c3e-1111-4222-8333-123456789abc"
SENSORS = [{"name": "HR", "type": "android.sensor.heart_rate", "id": 21}, {"name": "Accel", "type": "android.sensor.accelerometer", "id": 1},
           {"name": "Off", "type": "android.sensor.low_latency_offbody_detect", "id": 34}]


def part(base, number, lines, **extra):
    meta = {"format": 1, "session": ID, "mode": "night", "epoch_ms": 1_800_000_000_000, "part": number, "sensors": SENSORS} | extra
    (base / ID).mkdir(parents=True, exist_ok=True)
    (base / ID / f"{number:07d}.gz").write_bytes(gzip.compress((json.dumps(meta) + "\n" + "\n".join(lines) + "\n").encode()))


@pytest.fixture
def base(tmp_path, monkeypatch):
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path / "home"))
    ns = 1_000_000_000
    still = [f"{t * ns} 1 3 0.0 0.0 9.8" for t in range(60)]
    moving = [f"{t * ns} 1 3 0.0 0.0 {9.8 + (t % 2) * 4}" for t in range(60, 120)]
    alive = [f"{t * ns} -1 0 1 5" for t in range(120)]
    pulse = [f"{t * ns} 0 3 {60 + t // 60 * 20}.0" for t in range(0, 120, 2)] + [f"{5 * ns} 0 0 200.0", f"{6 * ns} 0 3 0.0"]
    part(tmp_path / "rec", 0, still + alive[:60] + pulse)
    part(tmp_path / "rec", 2, moving + alive[60:90] + [f"{100 * ns} 2 3 0.0", f"{120 * ns} -2 0 1"])
    return tmp_path / "rec"


def test_minutes_show_pulse_movement_and_gaps(base):
    s = watch.summary(ID, base)
    calm, busy = s["rows"]
    assert calm["pulse"] == 60 and calm["pulse_max"] == 60  # unreliable and empty readings are left out
    assert calm["movement"] == 0 and busy["movement"] > 1 and busy["off_wrist"]
    assert calm["recorded_seconds"] == 60 and busy["recorded_seconds"] == 30
    assert s["missing_parts"] == 1 and s["finished"]


def test_cache_notices_new_parts(base):
    assert watch.summary(ID, base) == watch.summary(ID, base)
    part(base, 3, ["130000000000 0 3 99.0"])
    assert watch.summary(ID, base)["rows"][-1]["pulse"] == 99


def test_damaged_part_does_not_hide_the_rest(base):
    (base / ID / "0000001.gz").write_bytes(b"broken")
    s = watch.summary(ID, base)
    assert s["damaged_parts"] == 1 and len(s["rows"]) == 2
    assert watch.recordings(base)[0]["id"] == ID


def test_raw_is_unchanged_and_limited(base):
    assert watch.raw(ID, 1, 0, 2, base=base) == {"rows": [[0, 3, 0, 0, 9.8], [1, 3, 0, 0, 9.8]]}
    assert watch.raw(ID, 1, 0, 60, limit=5, base=base)["cut_off_at_s"] == 4


def test_raw_includes_late_batches_across_parts(tmp_path):
    part(tmp_path, 0, ["1000000000 0 3 1", "901000000000 1 3 1 2 3"])
    part(tmp_path, 1, ["2000000000 0 3 2", "902000000000 0 3 3"])
    assert watch.raw(ID, 0, 0, 30, base=tmp_path)["rows"] == [[1, 3, 1], [2, 3, 2]]


@pytest.mark.parametrize("expected, matches", [(2, True), (3, False)])
def test_stop_counts_exclude_recorder_diagnostics(base, expected, matches):
    folder = base.parent / "counts"
    part(folder, 0, ["1 0 3 1", "2 -1 0 1 1", "3 -3 0 50 1000 0 0"])
    part(folder, 1, ["4 1 3 1 2 3", "5 -2 0 1"], final=True, recorded_rows=expected,
         unconfirmed_streams="{1}", raw_stop_bracketed=True)
    s = watch.summary(ID, folder)
    assert s["received_rows"] == 2 and s["recorded_rows"] == expected
    assert s["row_count_matches"] is matches
    assert s["raw_stop_bracketed"] and s["unconfirmed_streams"] == "{1}"
    assert s["finished"] and not s["interrupted"]


def test_counts_detect_sensor_mismatch_even_if_total_matches(base):
    folder = base.parent / "streams"
    part(folder, 0, ["1 0 3 1", "2 0 3 1", "3 -2 0 1"], final=True,
         recorded_rows=2, rows_by_sensor=[1, 1, 0])
    s = watch.summary(ID, folder)
    assert s["recorded_rows"] == s["received_rows"] == 2
    assert s["mismatched_streams"] == [0, 1] and not s["row_count_matches"]


@pytest.mark.parametrize("name", ["../../etc", "", "x" * 36])
def test_only_recordings_can_be_opened(base, name):
    with pytest.raises(ValueError):
        watch.summary(name, base)


def test_reads_what_the_watch_app_receiver_stores(base):
    """Checked against the real receiver."""
    import importlib.util
    from pathlib import Path
    path = Path(__file__).parents[1] / "pulse/archive.py"
    spec = importlib.util.spec_from_file_location("archive", path)
    archive = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(archive)
    archive.store(base.parent / "real", (base / ID / "0000000.gz").read_bytes())
    assert watch.summary(ID, base.parent / "real/sessions")["rows"][0]["pulse"] == 60
