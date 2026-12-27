"""One-line workout descriptions."""
import time

KM_PER_MILE = 1.609344
ICON = {"bike": "🚴", "treadmill": "🚶", "rower": "🚣", "elliptical": "🏃"}


def clock(seconds):
    m, s = divmod(int(round(seconds)), 60)
    h, m = divmod(m, 60)
    return f"{h}:{m:02}:{s:02}" if h else f"{m}:{s:02}"


def line(w):
    start = time.localtime(w['started_at'])
    when = time.strftime('%a %b',start) + f' {start.tm_mday} ' + time.strftime('%I:%M %p',start).lstrip('0')
    parts = [f"{when}  {ICON[w['kind']]} {clock(w['moving_s'])}"]
    if w["distance_m"] is not None:
        parts.append(f"{w['distance_m'] / 1000 / KM_PER_MILE:.2f} mi")
    if w["kind"] in ("rower", "elliptical") and w["avg_rate_per_min"] is not None:
        unit = "strokes" if w["kind"] == "rower" else "steps"
        parts.append(f"{w['avg_rate_per_min']:.0f} {unit}/min")
    if w["avg_power_w"] is not None:
        parts.append(f"{w['avg_power_w']:.0f} W avg")
    if w["avg_cadence_rpm"] is not None:
        parts.append(f"{w['avg_cadence_rpm']:.0f} rpm")
    if w["max_incline_pct"]:
        parts.append(f"incline up to {w['max_incline_pct']:.0f}%")
    if w["avg_heart_rate"] is not None:
        parts.append(f"{w['avg_heart_rate']:.0f} bpm")
    if w["kcal_estimate"] is not None:
        parts.append(f"~{w['kcal_estimate']:.0f} kcal")
    elif w["machine_kcal"] is not None:
        parts.append(f"{w['machine_kcal']:.0f} kcal (machine)")
    return ", ".join(parts)
