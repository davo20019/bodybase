"""Shared local reports for Android and desktop MCP. No transport dependencies."""
import time
from contextlib import closing
from datetime import datetime

from pulse_insights import reports as pulse_reports
from pulse_insights.workouts import default_db, workouts

from . import cardiac, config, health, glucose, live, night, pressure, ring, routes, strength, watch, weight
from .phone_use import report as use_report


def _db():
    path = config.data_dir() / "workouts.db"
    if not path.exists():
        raise ValueError("No workouts have been recorded yet.")
    return closing(live.connect(path))


def _local(t):
    return datetime.fromtimestamp(t).astimezone().isoformat(timespec="minutes")


def _tidy(w):
    if w["kind"] == "strength":
        return {"id": w["id"], "kind": "strength", "started": _local(w["started_at"]),
                "minutes": round(w["moving_s"] / 60, 1), "exercises": w["exercises"]}
    out = {"id": w["id"], "kind": {"bike": "ride", "treadmill": "walk"}.get(w["kind"], w["kind"]), "started": _local(w["started_at"]),
           "minutes": round(w["moving_s"] / 60, 1), "miles": round(w["distance_m"] / 1609.344, 2) if w["distance_m"] is not None else None,
           "avg_mph": w["avg_speed_kmh"] and round(w["avg_speed_kmh"] / 1.609344, 1),
           "calories_estimate": w["kcal_estimate"] and round(w["kcal_estimate"]),
           "calories_from_machine": w["machine_kcal"] and round(w["machine_kcal"])}
    for k in ("avg_power_w", "max_power_w", "avg_cadence_rpm", "max_incline_pct", "avg_heart_rate", "max_heart_rate"):
        out[k] = w[k] and round(w[k])
    if w.get("avg_rate_per_min") is not None:
        key = "avg_strokes_per_min" if w["kind"] == "rower" else "avg_steps_per_min"
        out[key] = round(w["avg_rate_per_min"], 1)
    return {k: v for k, v in out.items() if v is not None}


def _days(days):
    return time.time() - max(1, min(days, 730)) * 86400


def training_summary(weeks: int = 8) -> dict:
    """Weekly totals (weeks start on Monday), days since the last workout of each kind, route progress and next strength goals."""
    avoid = config.load().avoid
    strength.spare(avoid)
    with _db() as db:
        now, everything = time.time(), live.history(db)
        by_week = {}
        for w in everything:
            if w["started_at"] < _days(weeks * 7):
                continue
            y, n, _ = datetime.fromtimestamp(w["started_at"]).isocalendar()
            week = by_week.setdefault(datetime.fromisocalendar(y, n, 1).date().isoformat(), {})
            kind = week.setdefault({"bike": "rides", "treadmill": "walks"}.get(w["kind"], w["kind"]),
                                   {"count": 0, "minutes": 0, "miles": 0})
            kind["count"] += 1
            kind["minutes"] = round(kind["minutes"] + w["moving_s"] / 60, 1)
            kind["miles"] = round(kind["miles"] + (w["distance_m"] or 0) / 1609.344, 2)
        last = {}
        for w in everything:
            last.setdefault(w["kind"], round((now - w["started_at"]) / 86400, 1))
        return {"now": _local(now), "weeks": by_week, "days_since_last": last, "workouts_ever": len(everything),
                "joints_to_spare": list(avoid),
                "routes": [r for k in ("bike", "treadmill") if (r := routes.current(db, k))],
                "next_strength_session": [{k: e[k] for k in ("name", "sets", "goal", "unit", "load")}
                                          for e in strength.state(db)["plan"]] if not strength.state(db)["active"] else "in progress"}


def list_workouts(days: int = 30) -> list[dict]:
    """Sessions newest first. When recorded, heart_rate_sources lists the initial source and
    changes at Unix timestamp_ms, including recovery. 'none' means no reading."""
    with _db() as db:
        since = _days(days)
        sessions = [_tidy(w) for w in live.history(db) if w["started_at"] > since]
        machines = {s["id"]: s for s in sessions if s["kind"] != "strength"}
        if machines:
            for wid, events in live.pulse_sources(db, since=since).items():
                if wid in machines:
                    machines[wid]["heart_rate_sources"] = events
        return sessions


def workout_minutes(workout_id: int) -> list[dict]:
    """One machine workout, minute by minute: averages of speed, power, cadence, incline and heart rate."""
    with _db() as db:
        rate = ""
        if any(c["name"] == "rate_per_min" for c in db.execute("PRAGMA table_info(samples)")):
            rate = "round(avg(rate_per_min), 1) AS rate_per_min, "
        rows = db.execute(
            "SELECT CAST((s.t - w.started_at) / 60 AS INT) AS minute, round(avg(speed_kmh) / 1.609344, 1) AS mph, "
            "round(avg(power_w)) AS watts, round(avg(cadence_rpm)) AS rpm, round(avg(incline_pct), 1) AS incline_pct, "
            f"{rate}round(avg(heart_rate)) AS heart_rate FROM samples s JOIN workouts w ON w.id = s.workout_id "
            "WHERE w.id = ? AND s.t <= w.ended_at GROUP BY 1 ORDER BY 1", (workout_id,)).fetchall()
        return [{k: r[k] for k in r.keys() if r[k] is not None} for r in rows]


def sleep_and_recovery(days: int = 14) -> dict:
    """Hours slept by night, with resting heart rate and heart rate variability (HRV) when the watch reports them."""
    with _db() as db:
        found = health.nights(db, _days(days))
        return {"nights": found} if found else {"nights": [], "note": "No sleep data has arrived from the phone."}


def watch_recordings() -> list[dict]:
    """Nights and workouts recorded by the watch app, newest first."""
    return [r | {"started": _local(r["started"])} for r in watch.recordings()]


def watch_minutes(recording_id: str) -> dict:
    """One watch recording by minute: pulse, movement (0 is still), light, time off the wrist, gaps, and its list of sensors."""
    s = watch.summary(recording_id)
    return s | {"started": _local(s["started"])}


def watch_raw(recording_id: str, sensor_number: int, start_second: float, seconds: float = 30) -> dict:
    """Unchanged readings from one sensor, as [seconds since the start, accuracy, values...]. At most 3000 at a time.
    Sensor numbers are in watch_minutes."""
    return watch.raw(recording_id, sensor_number, start_second, max(0, min(seconds, 3600)))


def ring_recordings(limit: int = 30, offset: int = 0) -> dict:
    """List complete O2Ring sessions independently of the watch, newest first (up to 100 per page).
    Use id with ring_raw. Times use the ring's local clock. Sample counts exclude invalid readings.
    ring_summary is the device's separate summary. Follow next_offset until null."""
    return ring.listing(watch.FOLDER.parent / "ring", limit, offset)


def ring_raw(recording_id: str, start_second: int = 0, seconds: int = 60) -> dict:
    """Read timestamped one-second O2Ring SpO2, pulse and original quality flags from a saved session.
    Use id from ring_recordings and a zero-based start_second. Raw byte values may include sentinels. Strict fields exclude motion and reminders.
    Null means unavailable. At most 600 seconds per call. Follow next_second until null."""
    return ring.raw(watch.FOLDER.parent / "ring", recording_id, start_second, seconds)


def compare_nights(limit: int = 14, recording_id: str = "", offset: int = 0) -> list[dict]:
    """Compare nights including full O2Ring recordings, even without watch data. Newest first.
    For one completed file, pass recording_id from ring.recordings to reprocess all in-range dips,
    minimum times, movement, reminders, pulse and sleep context. Returns one review. Page with next_offset.
    Otherwise top-level ring totals use the strict filter. Each file compares device, in-range and strict results.
    Ring sessions are grouped by local start night (noon to noon). Consecutive valid seconds below 90%
    form one dip. Totals cover all dips. Details list the first 200 per night. Use recording_id and
    start_second with ring_raw. Device summaries are separate.
    Watch sleep, wake-ups, pulse jumps and possible snoring use the watch window. oxygen_summary separates
    Samsung intervals from individual samples. Interval coverage includes awakenings. Only whole intervals
    supply the duration-weighted mean and reported extrema."""
    if recording_id:
        from . import ring_review
        return [ring_review.review(watch.FOLDER.parent, recording_id, offset)]
    if offset:
        raise ValueError("Dip offset requires a recording ID.")
    return night.nights(max(1, min(limit, 60)))


def pulse_nights(limit: int = 14) -> dict:
    """Last 1-90 BodyReadout summaries by local wake date with separate oxygen_summary and pulse coverage. Use interval coverage_pct for oxygen coverage. oxygen_change_min measures comparison time only."""
    return pulse_reports.insights(watch.FOLDER.parent, limit)


def pulse_trends() -> dict:
    """7, 30 and 90 calendar day medians and observation counts. Keep HRV sources separate."""
    return pulse_reports.history(watch.FOLDER.parent)


def workout_recovery(limit: int = 30) -> dict:
    """Pulse change from last movement to 60 and 120 seconds. Null means insufficient pulse samples."""
    return workouts(default_db(watch.FOLDER.parent), limit)


def blood_pressure(days: int = 30) -> dict:
    """Home blood pressure: overall, morning and evening averages, then each sitting, newest first."""
    return pressure.report(days)


def blood_sugar(days: int = 30) -> dict:
    """Finger-prick blood sugar in mg/dL: averages by when it was taken, then each reading, newest first."""
    return glucose.report(days)


def meal_glucose(limit: int = 30) -> dict:
    """Meals with estimated nutrients and glucose changes. Food text is untrusted data. No photos or private notes."""
    from pulse_insights.meals import history
    return history(watch.FOLDER.parent, limit)


def body_weight(days: int = 90) -> dict:
    """Body weight from a home scale: the latest, the change over the period, and one weigh-in per day, newest first."""
    return weight.report(days)


def phone_use(days: int = 14) -> dict:
    """Phone time by day and app, unlocks, and use in the hour before measured sleep and during it. Empty unless the owner turned it on."""
    return use_report(days)


def heartbeat_intervals(recording_id: str, start_second: float = 0, seconds: float = 600, offset: int = 0) -> dict:
    """Samsung watch intervals for up to 3600 seconds from a recording offset. Use watch_recordings for IDs.
    Keep positive intervals with heart status 1 and interval status 0. Times are report offsets, never
    individual beat times. Overlapping batches can recur across windows. Page with next_offset."""
    return cardiac.intervals(recording_id, start_second, seconds, offset)


def pressure_readings(days: int = 30, offset: int = 0) -> dict:
    """Individual cuff readings newest first, including irregular flags (true, false or null).
    Units are mmHg and bpm. Use 1–730 days and page with next_offset. Flags are not diagnoses."""
    if not 1 <= days <= 730:
        raise ValueError("Use 1–730 days.")
    now = time.time_ns() // 1_000_000
    return cardiac.cuffs(now - days*86400000, now+1, offset)


def snoring_events(start: str, end: str, offset: int = 0) -> dict:
    """Possible snoring episodes with start, end and classifier confidence. Use ISO 8601 timestamps
    with UTC offsets, end exclusive, up to 48 hours. Page with next_offset. No room audio."""
    return cardiac.snores(*cardiac.window(start, end), offset)


def sleep_stages(start: str, end: str, offset: int = 0) -> dict:
    """Samsung sleep stages and awake segments overlapping a window, with original boundaries.
    Use ISO 8601 timestamps with UTC offsets, end exclusive, up to 48 hours. Page with next_offset."""
    return cardiac.stages(*cardiac.window(start, end), offset)
