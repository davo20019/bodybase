"""Read-only answers for Ask BodyReadout. All figures come from the existing local report readers."""
from collections import Counter
from datetime import datetime

from bodyreadout import queries


def count(n, label):
    return f"{n} {label}" + ("" if n == 1 else "s")


def reply(text, tip, details, report=None):
    if report and report.get("unreadable_files"):
        text += " Some records couldn’t be read, so this may be incomplete."
    return dict(text=text, tip=tip, details=details)


def fasting():
    report = queries.blood_sugar(30)
    value = report["fasting"]
    missing = report["not_labelled"]
    details = "Only readings marked fasting count. I don’t infer timing from the clock."
    if missing:
        details += f" I left out {count(missing['readings'], 'unlabelled reading')}."
    if not value:
        text = "I found no readings marked fasting in the last 30 days."
    else:
        n = value["readings"]
        text = (f"Your one fasting reading in the last 30 days was {value['average']} mg/dL." if n == 1 else
                f"Your fasting blood sugar averaged {value['average']} mg/dL across {n} readings in the last 30 days.")
        if n > 1:
            details += f" The readings ranged from {value['lowest']} to {value['highest']} mg/dL."
    if missing:
        tip = "Check the unlabelled readings in Blood sugar. Add a timing label only if you remember when you took the reading."
    elif not value or value["readings"] == 1:
        tip = "When you log a fasting reading, mark it as fasting so you can compare it with others taken under the same conditions."
    else:
        tip = "Use this average to compare fasting readings. Keep before- and after-meal readings separate."
    return reply(text, tip, details, report)


def cuff():
    report = queries.blood_pressure(30)
    def reading(item):
        return f"{item['systolic']}/{item['diastolic']} mmHg"
    average = report["average"]
    details = "Readings up to 10 minutes apart are grouped into one sitting. Each sitting counts once."
    if not average:
        return reply("I found no blood pressure readings in the last 30 days.",
                     "Check whether your cuff has synced on Today.", details, report)
    n = average["sittings"]
    text = (f"I found one sitting in the last 30 days, at {reading(average)}." if n == 1 else
            f"Your blood pressure averaged {reading(average)} across {n} sittings in the last 30 days.")
    morning, evening = report["morning"], report["evening"]
    if morning and evening:
        text += f" Mornings averaged {reading(morning)} and evenings averaged {reading(evening)}."
        details += f" Morning · {count(morning['sittings'], 'sitting')}. Evening · {count(evening['sittings'], 'sitting')}."
        tip = "Compare each new reading with the average for that time of day."
    elif n == 1:
        tip = "This is only one sitting. Look for readings on other days before drawing a conclusion."
    else:
        tip = "I can’t compare mornings with evenings yet. Compare readings taken at similar times of day."
    return reply(text, tip, details, report)


def pulse():
    report = queries.pulse_trends()
    if not report["through"]:
        return reply("I couldn’t find an overnight pulse report.", "Check for finished nights in Dashboard.",
                     "I use the overnight reports saved on this phone.")
    periods = report["calendar_days"]
    lines = [f"Median pulse through {report['through']}. These periods overlap."]
    for days in ("7", "30", "90"):
        hr = periods[days]["hr"]
        value = f"{hr['median']} bpm" if hr["median"] is not None else "No data"
        lines.append(f"{days} days · {value} · {count(hr['nights'], 'night')}")
    week, month = (periods[d]["hr"] for d in ("7", "30"))
    text = f"In the 7 days ending {report['through']}, "
    if week["nights"] < 2 or month["nights"] <= week["nights"]:
        text += (f"I found only one night at {week['median']} bpm." if week["nights"] == 1 else
                 "I found no usable nights." if not week["nights"] else
                 f"your median pulse was {week['median']} bpm. I have no earlier nights in the 30-day window.")
        tip = "Check Dashboard for gaps before comparing the week with the month."
    else:
        text += (f"your median overnight pulse was {week['median']} bpm across {week['nights']} nights. "
                 f"The 30-day median was {month['median']} bpm, including that week.")
        tip = "Look at the individual nights in Dashboard to see how consistently they match the weekly figure."
    return reply(text, tip, "\n".join(lines))


def workouts():
    rows = queries.list_workouts(7)
    if not rows:
        return reply("I found no completed workouts in the last 7 days.",
                     "If you trained, check Training for missing sessions before planning next week.",
                     "Only completed sessions in workout history count.")
    dates = [r["started"][:10] for r in rows]
    total = round(sum(r["minutes"] for r in rows), 1)
    text = f"You logged {count(len(rows), 'workout')} on {count(len(set(dates)), 'day')} in the last 7 days, totaling {total:g} min."
    # Offer a scheduling idea based on an actual session, without prescribing intensity.
    starts = [datetime.fromisoformat(r["started"]) for r in rows]
    slots = Counter("morning" if t.hour < 12 else "afternoon" if t.hour < 17 else "evening" for t in starts)
    slot, n = slots.most_common(1)[0]
    if n >= 2 and n > len(rows) / 2:
        tip = (f"You started {n} of {len(rows)} sessions in the {slot}. "
               f"Try reserving a regular {slot} slot next week.")
    else:
        tip = (f"Your most recent session was on {starts[0]:%A} at {starts[0]:%H:%M}. "
               "If that time worked for you, reserve the same slot next week.")
    return reply(text, tip, "\n".join(f"{t:%b %d, %H:%M} · {r['kind']} · {r['minutes']} min"
                                     for r, t in zip(rows, starts)))


def weight_change(unit):
    report = queries.body_weight(30)
    rows = report["weigh_ins"]
    details = "I use the first weigh-in of each day in the last 30 days."
    if len(rows) < 2:
        return reply("I need weigh-ins on at least two different days to show a change. "
                     f"I found {count(len(rows), 'day')} in the last 30 days.",
                     "Check that your scale readings have synced on Today.", details, report)
    first, last = rows[-1], rows[0]
    change = round(last[unit] - first[unit], 2)
    direction = f"{abs(change):g} {unit} " + ("higher" if change > 0 else "lower") if change else "the same"
    text = f"Your weight was {direction} on {last['day']} compared with {first['day']}."
    details += f" I found weigh-ins on {len(rows)} days.\n" + "\n".join(f"{r['day']} · {r[unit]} {unit}" for r in rows)
    tip = ("I found only two days. Compare weigh-ins taken at a similar time over several weeks before calling this a trend."
           if len(rows) == 2 else
           f"Check all {len(rows)} daily weigh-ins below to see whether the change was gradual or concentrated on one day.")
    return reply(text, tip, details, report)


def bedtime():
    report = queries.phone_use(14)
    nights = [(r["woke_on"], r["hour_before_sleep_minutes"]) for r in report["by_night"]
              if r["hour_before_sleep_minutes"] is not None]
    details = "I matched measured sleep with a full hour of phone records before it. Dates are wake-up dates."
    if not nights:
        return reply("I couldn’t match any sleep records with a full hour of phone data in the last 14 days.",
                     "Check whether phone use and sleep are both recorded for the same nights.", details, report)
    average = round(sum(m for _, m in nights) / len(nights))
    text = (f"In the last 14 days, you averaged {average} min on your phone in the hour before sleep "
            f"across {count(len(nights), 'night')}.")
    if len(nights) == 1:
        text = f"I found one complete night in the last 14 days, with {average} min of phone use in the hour before sleep."
    if average:
        tip = (f"If you want less screen time, try putting your phone away {count(min(average, 10), 'minute')} "
               "earlier this week. Check back to see if your average changes.")
    else:
        tip = "There’s little recorded screen time to cut back here. Check the nightly breakdown for exceptions."
    details += "\n" + "\n".join(f"{day} · {m} min" for day, m in nights)
    return reply(text, tip, details, report)


def answer(code, unit):
    if code == "WEIGHT_CHANGE" and unit in ("kg", "lb"):
        return weight_change(unit)
    readers = {"FASTING": fasting, "CUFF": cuff, "PULSE": pulse, "WORKOUTS": workouts, "BEDTIME": bedtime}
    if code not in readers:
        raise ValueError("Unknown report")
    return readers[code]()
