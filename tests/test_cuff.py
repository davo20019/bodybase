"""Synthetic cuff sessions and local ECG imports. No hardware or personal records."""

import gzip
import io
import json
import math
import time
import uuid

import pytest

from bodyreadout import cuff, cuff_csv, watch


@pytest.fixture
def event(tmp_path, monkeypatch):
    monkeypatch.setattr(watch, "FOLDER", tmp_path / "sessions")
    folder = tmp_path / "pressure"
    for group in ["quality", "bounds", "ecg"]:
        (folder / group).mkdir(parents=True)
    t = int(time.time() - 300) * 1000
    sid = uuid.uuid4()

    def write(group, row):
        (folder / group / f"{row['at']}.json").write_text(json.dumps(row))

    def reading(at, flag, side="right", features=7):
        write(
            "",
            dict(kind="pressure-v1", at=at, systolic=120, diastolic=76, irregular=flag),
        )
        write(
            "quality",
            dict(
                at=at,
                session=sid.hex,
                start=t + 1000,
                received=at + 2000,
                cuff="left",
                watch=side,
                ring="unknown",
                features=features,
                status=5,
            ),
        )

    def session(key, epoch, sensors, values, **extra):
        path = watch.FOLDER / str(key)
        path.mkdir(parents=True, exist_ok=True)
        meta = dict(
            mode="research",
            format=1,
            part=0,
            final=True,
            epoch_ms=epoch,
            session=str(key),
            sensors=sensors,
            **extra,
        )
        data = (
            json.dumps(meta)
            + "\n"
            + "".join(f"{ms * 1000000} {line}\n" for ms, line in values)
            + "40000000000 -2 0 1\n"
        )
        (path / "0000000.gz").write_bytes(gzip.compress(data.encode()))

    reading(t + 29000, True)
    write("bounds", dict(at=t + 1000, end=t + 31000, session=sid.hex))

    def capture(error=30):
        values = []
        for ms in range(0, 34000, 40):
            values.extend(
                [
                    (ms, "0 3 0 0 10"),
                    (ms, "3 0 " + str(round(200 + 100 * math.cos(ms * math.pi / 400)))),
                ]
            )
        values.extend(
            (i * 1000, "2 1 75 1 " + ("1200" if i == 12 else "800") + " 0")
            for i in range(3, 30)
        )
        session(
            sid,
            t,
            [{"id": n} for n in (1, 34, 91000, 91004)],
            sorted(values),
            cuffCapture=dict(uncertaintyMs=error, offsetMs=0, truncated=False),
        )

    return t, reading, write, session, capture


def test_quality_and_late_data(event):
    t, reading, _, _, capture = event
    early = cuff.investigate()
    assert early["watch"]["state"] == "recording unavailable or pending"
    assert (
        early["quality"]["fit"] == "clear" and early["quality"]["movement"] == "flagged"
    )
    capture()
    signal = cuff.investigate()["watch"]
    assert signal["large_changes"] == 2 and signal["intervals"]["review_windows"] == 0
    assert signal["state"] == "watch interval variation observed"
    assert signal["optical_candidate_peaks"] > 20 and signal["motion_samples"] > 500
    reading(t + 29000, True, side="left", features=4)
    other = cuff.investigate()
    assert other["quality"]["movement"] == "unsupported"
    assert other["watch"]["state"] == "same arm or unknown placement"
    capture(-1)
    assert "uncertain" in cuff.investigate()["watch"]["state"]


def test_unlinked_ecg_and_duplicate_session(event):
    t, reading, write, session, capture = event
    capture()
    reading(t + 26000, False)
    exact, manual = uuid.uuid4(), uuid.uuid4()
    write("ecg", dict(at=t + 29000, session=str(exact)))
    sensors = [dict(id=91002, type="samsung.sdk.ecg")]
    for key in (manual, exact):
        session(key, t + 36000, sensors, [(0, "0 0 22 0 0"), (100, "0 0 22 1 0")])
    report = cuff.investigate(ecg_access=True)
    assert (
        report["timing"] == "timestamp only"
        and report["watch"]["state"] == "ambiguous session"
    )
    assert report["ecg"]["linked"]["recording_id"] == str(exact)
    assert report["ecg"]["nearby_only"][0]["recording_id"] == str(manual)
    assert report["comparison"]["unflagged"]["readings"] == 1
    assert not cuff.investigate(1, ecg_access=True)["ecg"]["linked"]


def test_read_grants(event):
    assert not cuff.tools({"pressure_readings": None})
    readers = dict.fromkeys(
        ["heartbeat_intervals", "watch_raw", "watch_recordings", "pressure_readings"]
    )
    (query,) = cuff.tools(readers, set(readers))
    assert not set(query()) & {"ecg", "ring", "continuous_ecg"}
    with pytest.raises(ValueError):
        query(-1)
    with pytest.raises(ValueError):
        query(limit=101)


def test_csv_limited_to_marked_window(event, tmp_path):
    t, *_ = event
    data = "timestamp_ms,ecg_mv\n" + "".join(
        f"{t + i},0.1\n" for i in [0, 1000, 1002, 1004, 2000, 2002, 31000]
    )
    for _ in range(2):
        assert cuff_csv.ingest(tmp_path, io.BytesIO(data.encode())) == 7
    (result,) = cuff.investigate(imported=True)["continuous_ecg"]
    assert result["samples"] == 5 and result["gaps"] == 1 and result["observed_ms"] == 6
    for broken in [
        "",
        "timestamp_ms,ecg_mv\n1,0",
        data + f"{t},0\n",
        data + f"{t + 33000},nan\n",
    ]:
        with pytest.raises(ValueError):
            cuff_csv.ingest(tmp_path, io.BytesIO(broken.encode()))
    assert len(list((tmp_path / "pressure" / "continuous").iterdir())) == 1
