"""Reads the sensor recordings a watch app sends to this computer. Never changes them.

Each recording is a folder of gzip parts. A part is one line of JSON (start time, sensors), then one line
per reading: nanoseconds since the start, sensor number, accuracy, values. Sensor -1 is a once-a-second
heartbeat from the recorder, so silence can be told apart from missing data. -2 marks the end.
"""
import gzip
import json
import math
import re
from pathlib import Path

from .config import data_dir

from pulse_insights.platform_io import data_path

FOLDER = data_path("pulse") / "sessions"
HEART, ACCELEROMETER, LIGHT, OFF_BODY = 21, 1, 5, 34  # Android sensor types
VERSION = 3  # of the cached summaries
LIVE = FOLDER.parent / "live-pulse.json"  # the newest heart rate the watch sent over Wi-Fi during a workout


def live_pulse(path=LIVE):
    """(time measured, beats per minute), or None. The file stays after a workout, so check the time."""
    try:
        with open(path, "rb") as f:
            r = json.loads(f.read(1000))
        at, bpm = r["at"], r["bpm"]
        if r["kind"] == "live-pulse-v1" and type(at) is int and type(bpm) is int and 20 <= bpm <= 250:
            return at / 1000, bpm
    except (OSError, ValueError, KeyError, TypeError, RecursionError):
        pass
    return None


def _folder(session, base):
    if not re.fullmatch(r"[0-9a-f-]{36}", session) or not (base / session).is_dir():
        raise ValueError("No such recording. Call watch_recordings for the list.")
    return base / session


def _part(path):
    head, _, body = gzip.decompress(path.read_bytes()).partition(b"\n")
    meta = json.loads(head)
    if meta["format"] != 1:
        raise ValueError(f"unknown recording format {meta['format']}")
    return meta, body.decode()


def _readings(folder, problems, only_sensor=None):
    """Every reading in order, skipping damaged parts and noting missing ones."""
    expected = 0
    for path in sorted(folder.glob("*.gz")):
        number = int(path.stem)
        problems["missing_parts"] += number - expected
        expected = number + 1
        try:
            meta, body = _part(path)
        except (OSError, EOFError, ValueError, KeyError):
            problems["damaged_parts"] += 1
            continue
        for line in body.splitlines():
            if only_sensor is not None and int(line.split(None, 2)[1]) != only_sensor:
                continue
            ns, sensor, accuracy, *values = line.split()
            yield meta, int(ns) / 1e9, int(sensor), int(accuracy), [float(v) for v in values]


def _summarize(folder):
    problems, minutes, counts, meta, finished, last = {"missing_parts": 0, "damaged_parts": 0}, {}, {}, None, False, 0
    for meta, t, sensor, accuracy, values in _readings(folder, problems):
        if sensor == -2:
            finished = True
            continue
        last = max(last, t)
        m = minutes.setdefault(max(0, int(t // 60)), {"beats": [], "n": 0, "sum": 0.0, "squares": 0.0, "light": [], "off": False, "alive": 0})
        if sensor == -1:
            m["alive"] += 1
            continue
        if sensor < 0:  # Battery, timing and other recorder diagnostics have no sensor index.
            continue
        counts[sensor] = counts.get(sensor, 0) + 1
        kind = meta["sensors"][sensor]["id"]
        if kind == HEART and accuracy > 0 and values[0] > 0:
            m["beats"].append(values[0])
        elif kind == ACCELEROMETER:
            size = math.hypot(*values[:3])
            m["n"], m["sum"], m["squares"] = m["n"] + 1, m["sum"] + size, m["squares"] + size * size
        elif kind == LIGHT:
            m["light"].append(values[0])
        elif kind == OFF_BODY and values[0] == 0:
            m["off"] = True
    if meta is None:
        raise ValueError("Nothing in this recording can be read.")
    if finished and meta.get("final") is True and type(meta.get("recorded_rows")) is int:
        problems["recorded_rows"] = meta["recorded_rows"]
        problems["received_rows"] = sum(counts.values())
        problems["row_count_matches"] = problems["received_rows"] == problems["recorded_rows"]
        expected = meta.get("rows_by_sensor")
        if isinstance(expected, list):
            problems["mismatched_streams"] = [
                i for i in range(max(len(expected), len(meta["sensors"])))
                if i >= len(expected) or i >= len(meta["sensors"]) or expected[i] != counts.get(i, 0)
            ]
            if problems["mismatched_streams"]:
                problems["row_count_matches"] = False
        if "unconfirmed_streams" in meta:
            problems["unconfirmed_streams"] = meta["unconfirmed_streams"]
            problems["raw_stop_bracketed"] = meta.get("raw_stop_bracketed") is True
    rows = []
    for number, m in sorted(minutes.items()):
        row = {"minute": number, "recorded_seconds": min(m["alive"], 60)}
        if m["beats"]:
            row |= {"pulse": round(sum(m["beats"]) / len(m["beats"])), "pulse_min": round(min(m["beats"])),
                    "pulse_max": round(max(m["beats"])), "pulse_readings": len(m["beats"])}
        if m["n"] > 1:
            mean = m["sum"] / m["n"]
            row["movement"] = round(math.sqrt(max(0, m["squares"] / m["n"] - mean * mean)), 3)
        if m["light"]:
            row["light"] = round(sum(m["light"]) / len(m["light"]), 1)
        if m["off"]:
            row["off_wrist"] = True
        rows.append(row)
    return {"id": meta["session"], "mode": meta["mode"], "started": meta["epoch_ms"] / 1000, "minutes": round(last / 60, 1),
            "finished": finished, "interrupted": finished and meta.get("interrupted") is True, **problems, "rows": rows,
            "sensors": [{"number": i, "name": s["name"], "type": s["type"], "readings": counts.get(i, 0)}
                        for i, s in enumerate(meta["sensors"])]}


def summary(session, base=None):
    """The recording by minute. Kept in a small cache, since a whole night takes a while to read."""
    folder = _folder(session, base or FOLDER)
    state = [VERSION, sorted((p.name, p.stat().st_size) for p in folder.glob("*.gz"))]
    cache = data_dir() / "watch-summaries" / f"{session}.json"
    try:
        saved = json.loads(cache.read_text())
        if saved["state"] == json.loads(json.dumps(state)):
            return saved["summary"]
    except (OSError, ValueError, KeyError):
        pass
    result = _summarize(folder)
    cache.parent.mkdir(mode=0o700, exist_ok=True)
    cache.write_text(json.dumps({"state": state, "summary": result}))
    return result


def recordings(base=None):
    base, out = base or FOLDER, []
    for folder in base.iterdir() if base.is_dir() else ():
        for path in sorted(folder.glob("*.gz")):
            try:
                meta, _ = _part(path)
            except (OSError, EOFError, ValueError, KeyError):
                continue
            out.append({"id": folder.name, "mode": meta["mode"], "started": meta["epoch_ms"] / 1000})
            break
    return sorted(out, key=lambda r: -r["started"])


def raw(session, sensor, start_s, seconds, limit=3000, base=None):
    """Unchanged readings from one sensor. Says so if there were more than the limit."""
    folder, rows = _folder(session, base or FOLDER), []
    # Samsung can deliver a batch several minutes behind another sensor's
    # clock. A later timestamp elsewhere in the archive is not an end marker.
    for _, t, _, accuracy, values in _readings(folder, {"missing_parts": 0, "damaged_parts": 0}, sensor):
        if start_s <= t < start_s + seconds:
            if len(rows) == limit:
                return {"rows": rows, "cut_off_at_s": rows[-1][0]}
            rows.append([round(t, 4), accuracy, *values])
    return {"rows": rows}
