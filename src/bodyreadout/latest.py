"""The newest reading of each kind as one plain sentence, ready to pass on. Facts only: no advice, no judgment."""
from datetime import datetime

from . import glucose, pressure, weight

AGAIN = 1800  # seconds; the same weight again this soon is the same weigh-in


def _at(ms):
    t = datetime.fromtimestamp(ms / 1000)
    clock, today = t.strftime("%I:%M %p").lstrip("0"), datetime.now()
    if t.date() == today.date():
        return f"at {clock}"
    day = f"{t:%b} {t.day}" + ("" if t.year == today.year else f", {t.year}")
    return f"on {day} at {clock}"


def blood_sugar():
    rows = glucose.readings()[0]
    return f"Blood sugar {rows[-1]['mg_dl']} mg/dL {_at(rows[-1]['at'])}" if rows else ""


def blood_pressure():
    """The newest reading itself, not the average of the sitting: an average can hide a high one."""
    rows = pressure.readings()[0]
    return f"Blood pressure {rows[-1]['systolic']}/{rows[-1]['diastolic']} mmHg {_at(rows[-1]['at'])}" if rows else ""


def body_weight():
    """Stepping on again with the same result keeps the time of the first, so the sentence stays the same."""
    rows = weight.readings()[0]
    if not rows:
        return ""
    pounds, at = f"{rows[-1]['kg'] * weight.LB:.1f}", rows[-1]["at"]
    for d in rows[-2::-1]:
        if f"{d['kg'] * weight.LB:.1f}" != pounds or at - d["at"] > AGAIN * 1000:
            break
        at = d["at"]
    return f"Weight {pounds} lb {_at(at)}"
