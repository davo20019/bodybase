"""The on-device assistant's read-only tools. Model output is data, never a callable or a query."""
from collections import defaultdict
from datetime import date, datetime, timedelta
import json
import math
import re
from statistics import mean, median

from bodyreadout import queries
from pulse_insights import fragmentation, reports

# A field chooses a reader and a numeric projection. No notes, app names, photos or raw sensors.
FIELDS = {
    "SLEEP": ("Sleep", "min", "nights"),
    "AWAKE": ("Awake during sleep", "min", "nights"),
    "PULSE": ("Overnight pulse", "bpm", "nights"),
    "HRV": ("Shared HRV", "ms", "nights"),
    "WORKOUT": ("Workout duration", "min", "training"),
    "RIDE": ("Ride duration", "min", "training"),
    "WALK": ("Walk duration", "min", "training"),
    "STRENGTH": ("Strength training", "min", "training"),
    "SCREEN": ("Full-day phone use", "min", "phone"),
    "BEDTIME": ("Phone use in the hour before sleep", "min", "phone"),
    "WEIGHT": ("Weight", "", "scale"),
    "PRESSURE": ("Blood pressure", "mmHg", "cuff"),
    "MORNING_BP": ("Morning blood pressure", "mmHg", "cuff"),
    "EVENING_BP": ("Evening blood pressure", "mmHg", "cuff"),
    "FASTING": ("Fasting blood sugar", "mg/dL", "sugar"),
    "BEFORE_MEAL": ("Before-meal blood sugar", "mg/dL", "sugar"),
    "AFTER_MEAL": ("After-meal blood sugar", "mg/dL", "sugar"),
    "PROTEIN": ("Estimated protein per meal", "g", "meals"),
    "CARBS": ("Estimated carbs per meal", "g", "meals"),
    "CALORIES": ("Estimated calories per meal", "kcal", "meals"),
}
OPERATIONS = {"DAILY", "SUMMARY", "AVERAGE", "COUNT", "TOTAL", "MIN", "MAX", "LATEST", "PAIR", "DAYTYPE", "CHANGE", "COMPARE", "RELATE"}
OVERVIEW = ("SLEEP", "WORKOUT", "BEDTIME", "WEIGHT", "PULSE", "PRESSURE", "FASTING")
DAY = timedelta(days=1)
BEDTIME_PAIRS = 14


def parse(plan):
    if not isinstance(plan, str) or len(plan) > 512 or not re.fullmatch(r"[a-zA-Z0-9_ ,]+", plan.strip()):
        return None
    tokens = plan.upper().replace(",", " ").split()
    if len(tokens) < 3:
        return None
    operation, period, *fields = tokens
    if operation not in OPERATIONS or len(set(fields)) != len(fields):
        return None
    if fields == ["OVERVIEW"] and operation == "SUMMARY":
        fields = list(OVERVIEW)
    elif not set(fields) <= FIELDS.keys():
        return None
    if operation == "RELATE" and (len(fields) != 2 or any(FIELDS[f][2] in ("meals", "cuff") for f in fields)):
        return None
    if operation in ("TOTAL", "MIN", "MAX") and any(FIELDS[f][2] == "cuff" for f in fields):
        return None
    if operation == "TOTAL" and not all(FIELDS[f][2] in ("training", "phone", "meals") or f in ("SLEEP", "AWAKE") for f in fields):
        return None
    today = date.today()
    end = today
    if period == "ALL":
        if operation == "COMPARE":
            operation = "DAILY"
        return operation, fields, date.min, date.min, today
    if period == "YESTERDAY":
        end, days = today - DAY, 1
    elif period == "THISWEEK":
        days = today.weekday() + 1
    elif period == "LASTWEEK":
        end, days = today - (today.weekday() + 1) * DAY, 7
    elif period == "LASTMONTH":
        end = today.replace(day=1) - DAY
        days = end.day
    elif period == "THISMONTH":
        days = today.day
    elif period.isdecimal() and 1 <= int(period) <= (today-date.min).days // 2:
        days = int(period)
    else:
        return None
    start = end - (days - 1) * DAY
    before = start - days * DAY if operation == "COMPARE" else start
    return operation, fields, before, start, end


def instructions():
    # A small model is more accurate when calculation and tool discovery are separate.
    return """Return just one calculation as in the examples. For questions needing other tools or detailed reasoning return LOOKUP.
Actions: DAILY (compare dates individually), AVERAGE, TOTAL, MIN, MAX, LATEST, CHANGE, COUNT, COMPARE, RELATE, SUMMARY.
Time: ALL (entire history), number of days (default 14), YESTERDAY, LASTWEEK, THISWEEK, LASTMONTH, THISMONTH.
Measurements: SLEEP AWAKE PULSE HRV WORKOUT RIDE WALK STRENGTH SCREEN (whole day) BEDTIME (screen time before sleep) WEIGHT PRESSURE MORNING_BP EVENING_BP FASTING PREMEAL POSTMEAL PROTEIN CARBS CALORIES.
Question: How much time do I spend on my phone at night before I sleep?
Plan: SUMMARY 14 BEDTIME
Question: How has my fasting blood sugar been over the last 24 days?
Plan: SUMMARY 24 FASTING
Question: What was my most recent blood pressure?
Plan: PRESSURE
Question: What was my last blood sugar?
Plan: GLUCOSE
Question: How was my blood pressure two days ago?
Plan: NONE
Question: How was my blood pressure today?
Plan: SUMMARY 1 PRESSURE
Question: Did I log any blood pressure yesterday?
Plan: SUMMARY YESTERDAY PRESSURE
Question: Average overnight heart rate in the last 9 days?
Plan: AVERAGE 9 PULSE
Question: What did I weigh most recently?
Plan: WEIGHT
Question: What was my average fasting blood sugar last week?
Plan: AVERAGE LASTWEEK FASTING
Question: Compare exercise and rest for the past 20 days to the 20 days before.
Plan: COMPARE 20 WORKOUT SLEEP
Question: Did I gain weight over two weeks?
Plan: CHANGE 14 WEIGHT
Question: How has my weight changed over the past three weeks?
Plan: CHANGE 21 WEIGHT
Question: How much did I use my phone today?
Plan: SUMMARY 1 SCREEN
Question: Any tips for less time on my phone before sleep?
Plan: SUMMARY 14 BEDTIME
Question: Is time on my phone at bedtime related to my sleep duration?
Plan: RELATE 30 BEDTIME SLEEP
Question: How long was my longest walk last month?
Plan: MAX LASTMONTH WALK
Question: How many rides did I do this week?
Plan: COUNT THISWEEK RIDE
Question: What can you tell me about my day?
Plan: SUMMARY 1 OVERVIEW
Question: Can you diagnose me or tell me what medication to use?
Plan: NONE
Question: Am I sick?
Plan: NONE
Question: How was my blood pressure this week?
Plan: SUMMARY THISWEEK PRESSURE
Question: Did I sleep less after more phone use before bed?
Plan: RELATE 30 BEDTIME SLEEP
Question: How did I do yesterday?
Plan: SUMMARY YESTERDAY OVERVIEW
Question: Average time asleep and average workout minutes over 5 days?
Plan: AVERAGE 5 SLEEP WORKOUT
Question: Compare my workouts across every day on record.
Plan: DAILY ALL WORKOUT
Question: What sensors does my watch use?
Plan: LOOKUP
Question: Is my overnight heart rate related to my exercise?
Plan: RELATE 30 WORKOUT PULSE
"""


_NUMBERS = "zero one two three four five six seven eight nine ten eleven twelve".split()
_PERIOD = re.compile(r"\b(\d+|" + "|".join(_NUMBERS) + r")[ -]+(days?|nights?|weeks?)\b")
_NAMED = {"today":"1", "yesterday":"YESTERDAY", "last night":"1", "this week":"THISWEEK",
          "last week":"LASTWEEK", "this month":"THISMONTH", "last month":"LASTMONTH"}


_HISTORY = re.compile(r"\b(?:all(?: of)?(?: the| my| our)? (?:days|nights|time|records|history|data|dates|readings|available|recorded)|every (?:recorded |available )?(?:day|night|date|reading)|(?:whole|entire|full|complete) (?:history|record|period)|since (?:the beginning|i started)|ever recorded)\b")
_DAILY = re.compile(r"\b(?:compar\w*|each|every|by day|by night|daily|nightly|breakdown|variation|vary|side by side)\b")


def duration(match):
    number, unit = match.groups()
    days = int(number) if number.isdecimal() else _NUMBERS.index(number)
    return days * (7 if unit.startswith("week") else 1)


def explicit_days(question):
    matches = list(_PERIOD.finditer(question.lower()))
    return duration(matches[0]) if len(matches)==1 else None


def scope(question):
    """Return the explicit time window and whether it was the only instruction."""
    text = question.strip().lower().rstrip("?.! ")
    matches = list(_PERIOD.finditer(text))
    period = None
    if len(matches) == 1:
        period = str(duration(matches[0]))
        rest = text[:matches[0].start()] + text[matches[0].end():]
    else:
        named = [k for k in _NAMED if re.search(r"\b" + k + r"\b", text)]
        if len(named) == 1 and not matches:
            period = _NAMED[named[0]]
            rest = text.replace(named[0], "")
    history = bool(_HISTORY.search(text)) and not matches and not period
    if history:
        period = "ALL"
        rest = _HISTORY.sub("", text)
    only_time = bool(period and re.fullmatch(
            r"(?:and )?(?:what about|how about|for|over|show me|try)?\s*(?:the )?(?:last|past|previous)?\s*", rest))
    return period, only_time


def resolve(raw, question, previous=""):
    """Check explicit dates and carry forward the last validated operation for time-only follow-ups."""
    text = question.strip().lower().rstrip("?.! ")
    period, only_time = scope(question)
    history = period == "ALL"
    if only_time and parse(previous):
        tokens = previous.split()
    else:
        if raw.strip().upper() in ("", "NONE") and history and _DAILY.search(text):
            # Resolve clear field names even if the model has declined to plan.
            words = {w.upper() for w in re.findall(r"[a-z]+", text)}
            if words & {"SLEEPING", "SLEPT", "ASLEEP"}:
                words.add("SLEEP")
            fields = [f for f in FIELDS if f in words or f+"S" in words]
            if fields and not words & {"DIAGNOSE", "MEDICINE", "PRESCRIBE", "MEDICATION"}:
                raw = "DAILY ALL " + " ".join(fields)
        if len(raw) > 512 or not re.fullmatch(r"[A-Za-z0-9_, ]+", raw.strip()):
            return ""
        tokens = raw.upper().replace(",", " ").split()
    if history and _DAILY.search(text) and tokens and tokens[0] in ("SUMMARY", "COMPARE", "CHANGE"):
        tokens[0] = "DAILY"
    if len(tokens) == 1:
        if tokens[0] in FIELDS and period:
            tokens = ["DAILY" if history else "SUMMARY", period, tokens[0]]
        else:
            return tokens[0] if tokens[0] in ("TODAY", "GLUCOSE", "WEIGHT", "PRESSURE") else ""
    if len(tokens) == 2 and tokens[0] in FIELDS and tokens[1] == period:
        tokens = ["DAILY" if history else "SUMMARY", period, tokens[0]]
    if len(tokens) < 3:
        return ""
    if period:
        tokens[1] = period
    aliases = {"PREMEAL":"BEFORE_MEAL", "POSTMEAL":"AFTER_MEAL"}
    plan = " ".join(aliases.get(token, token) for token in tokens)
    return plan if parse(plan) else ""


def staged_nights(home):
    """Use the same stage calculation as Dashboard, including nights with no watch recording."""
    by_date = {}
    for path in (home / "health").glob("*-stage.json"):
        try:
            doc = json.loads(path.read_bytes())
            day = datetime.fromtimestamp(doc["end"]/1000).date().isoformat()
            metrics = fragmentation(doc["records"], [])
            # Repeated syncs and naps can share a wake date. Use its longest sleep.
            if (metrics["staged_sleep_min"] or 0) > by_date.get(day, {}).get("staged_sleep_min", 0):
                by_date[day] = metrics
        except (ValueError, TypeError, KeyError, OSError, OverflowError):
            continue
    return by_date


class Data:
    """Fetch each needed query once per turn. Keep results inside this call."""
    def __init__(self, first, end, unit):
        self.first, self.end, self.unit = first, end, unit
        self.days = (date.today() - first).days + 1
        self.sources, self.warnings = [], []
        self.values = defaultdict(list)
        self.kinds = {}

    def add(self, field, stamp, value):
        if value is None:
            return
        day = stamp[:10]
        if self.first.isoformat() <= day <= self.end.isoformat():
            numbers = value if isinstance(value, tuple) else (value,)
            if all(type(n) in (int, float) and math.isfinite(n) for n in numbers):
                self.values[field].append((stamp, numbers))

    def fetch(self, reader, limit, label):
        self.sources.append(label)
        result = reader(limit)
        if isinstance(result, dict) and result.get("unreadable_files"):
            self.warnings.append(f"Some records in {label} couldn’t be read.")
        return result

    def load(self, fields):
        # Use the same readers as the phone MCP server. No transport, grant, or write tools here.
        groups = {FIELDS[f][2] for f in fields}
        days = self.days + 1  # readers use rolling hours, then we filter to local calendar dates
        for group, cap, source in (("training",730,"Workouts"), ("phone",365,"Phone use"),
                                   ("scale",3650,"Weight"), ("cuff",730,"Blood pressure"), ("sugar",730,"Blood sugar")):
            if group in groups and days > cap:
                self.warnings.append(f"{source} covers up to the last {cap} days.")
        if "nights" in groups:
            if self.days > 90:
                nights = dict(nights=reports.read_index(queries.watch.FOLDER.parent))
                self.sources.append("Dashboard history")
            else:
                nights = self.fetch(queries.pulse_nights, 90, "Dashboard nights")
            for r in nights["nights"]:
                if not r.get("baselineEligible") or not r.get("metrics"):
                    continue
                m = r["metrics"]
                self.add("SLEEP", r["date"], m.get("staged_sleep_min"))
                self.add("AWAKE", r["date"], m.get("awake_min"))
                self.add("PULSE", r["date"], r.get("hr"))
                self.add("HRV", r["date"], m.get("shared_rmssd_ms"))
            if set(fields) & {"SLEEP", "AWAKE"}:
                stages = staged_nights(queries.watch.FOLDER.parent)
                for field, key in (("SLEEP","staged_sleep_min"), ("AWAKE","awake_min")):
                    if field not in fields:
                        continue
                    existing = {d for d,_ in self.values[field]}
                    for day in stages.keys() - existing:
                        self.add(field, day, stages[day].get(key))
                if stages:
                    self.sources.append("Sleep stages (longest session on other wake dates)")
            # Fall back per field, never merge two methods in one time series.
            need = {f for f in fields if f in ("SLEEP", "HRV") and not self.values[f]}
            if need:
                if days > 730:
                    self.sources.append("Imported sleep and recovery")
                    with queries._db() as db:
                        recovery = dict(nights=queries.health.nights(db, 0))
                else:
                    recovery = self.fetch(queries.sleep_and_recovery, days, "Imported sleep and recovery")
                for r in recovery["nights"]:
                    if "SLEEP" in need and r.get("slept_hours") is not None:
                        self.add("SLEEP", r["date"], r["slept_hours"] * 60)
                    if "HRV" in need:
                        self.add("HRV", r["date"], r.get("hrv_ms"))
        if "training" in groups:
            for r in self.fetch(queries.list_workouts, days, "Completed workouts"):
                self.kinds[r["started"]] = r["kind"]
                self.add("WORKOUT", r["started"], r["minutes"])
                if r["kind"] in ("ride", "walk", "strength"):
                    self.add(r["kind"].upper(), r["started"], r["minutes"])
        if "phone" in groups:
            usage = self.fetch(queries.phone_use, days, "Phone use")
            for r in usage["by_day"]:
                if r["whole_day"]:
                    self.add("SCREEN", r["date"], r["minutes"])
            for r in usage["by_night"]:
                self.add("BEDTIME", r["woke_on"], r["hour_before_sleep_minutes"])
        if "scale" in groups:
            for r in self.fetch(queries.body_weight, days, "First daily weigh-ins")["weigh_ins"]:
                self.add("WEIGHT", r["day"], r[self.unit])
        if "cuff" in groups:
            for r in self.fetch(queries.blood_pressure, days, "Cuff sittings")["sittings"]:
                pair = r["systolic"], r["diastolic"]
                self.add("PRESSURE", r["at"], pair)
                if r["part_of_day"] in ("morning", "evening"):
                    self.add(r["part_of_day"].upper() + "_BP", r["at"], pair)
        if "sugar" in groups:
            for r in self.fetch(queries.blood_sugar, days, "Blood sugar by timing")["readings"]:
                if r["when"] in ("fasting", "before_meal", "after_meal"):
                    self.add(r["when"].upper(), r["at"], r["mg_dl"])
        if "meals" in groups:
            meals = self.fetch(queries.meal_glucose, 180, "Meals with nutrition estimates")["meals"]
            if len(meals) == 180 and meals[-1]["local_time"][:10] >= self.first.isoformat():
                self.warnings.append("Only the latest 180 meals were checked.")
            for r in meals:
                for field, key in (("CARBS", "carbs_g"), ("PROTEIN", "protein_g"), ("CALORIES", "kcal")):
                    self.add(field, r["local_time"], (r.get("nutrition") or {}).get(key))
        for rows in self.values.values():
            rows.sort(key=lambda row: row[0])

    def fmt(self, field, numbers, signed=False):
        unit = FIELDS[field][1] or self.unit
        digits = 2 if field == "WEIGHT" else 1
        return "/".join(format(round(n, digits), "+g" if signed else "g") for n in numbers) + " " + unit

    def daily(self, field):
        grouped = defaultdict(list)
        for stamp, values in self.values[field]:
            grouped[stamp[:10]].append(values)
        fn = sum if FIELDS[field][2] == "training" else mean
        return [(day, tuple(fn(col) for col in zip(*rows))) for day, rows in sorted(grouped.items())]

    def daily_display(self, field, values):
        if field in ("SLEEP", "AWAKE", "BEDTIME", "SCREEN", "WORKOUT", "WALK", "RIDE", "STRENGTH"):
            hours, minutes = divmod(round(values[0]), 60)
            return f"{hours} h {minutes:02} min" if hours else f"{minutes} min"
        return self.fmt(field, values)

    def average_summary(self, field, rows, *, expand=False, daily=False):
        """Explain the same observations used for the mean, without asking the model for facts."""
        label, unit, group = FIELDS[field]
        if daily:
            label = label.removesuffix(" per meal")
        night = group == "nights" or field == "BEDTIME"
        noun = "night" if night else "day" if daily else {
            "training":"session", "cuff":"sitting", "sugar":"reading", "meals":"meal"}.get(group, "day")
        def show(value):
            if unit == "min" and 0 < value[0] < 0.05:
                return "less than 0.1 min"
            if unit == "min" and 0 < value[0] < 1:
                return self.fmt(field, value)
            return self.daily_display(field, value)
        def when(row):
            stamp = row[0]
            day = date.fromisoformat(stamp[:10])
            suffix = f", {day.year}" if day.year != date.today().year else ""
            clock = " at " + stamp[11:16] if len(stamp) >= 16 else ""
            return f"{day.strftime('%b')} {day.day}{suffix}{clock}"
        n = len(rows)
        avg = show([mean(col) for col in zip(*(v for _,v in rows))])
        if n == 1:
            if field == "SLEEP":
                return f"I found one recorded night. You slept {avg} on the night ending {when(rows[0])}."
            return f"{label} was {avg} on {when(rows[0])}. I found only one {noun} in this period."
        if field == "SLEEP":
            text = f"You averaged {avg} of sleep across {n} recorded nights."
        elif field == "SCREEN":
            text = f"You averaged {avg} of screen time across {n} full days."
        elif field == "BEDTIME":
            text = f"In the hour before sleep, you averaged {avg} on your phone across {n} nights."
        else:
            text = f"{label} averaged {avg} across {n} recorded {noun}s."
        if not expand:
            return text
        if self.first != date.min and (night or field in ("SCREEN","WEIGHT")):
            days = (self.end - self.first).days + 1
            recorded = len({stamp[:10] for stamp,_ in rows})
            if recorded < days:
                if field == "SLEEP" and recorded == n:
                    text = f"You averaged {avg} of sleep per night. I have sleep data for {n} of the {days} nights in this period."
                else:
                    text += f" I have readings for {recorded} of the {days} {noun}s in this period."
        if len(rows[0][1]) != 1:
            return text + f" The latest reading was {show(rows[-1][1])} on {when(rows[-1])}."
        low, high = min(rows, key=lambda r:r[1]), max(rows, key=lambda r:r[1])
        if show(low[1]) == show(high[1]):
            return text + (" You slept the same amount each night, rounded to the nearest minute."
                           if field == "SLEEP" else f" All {n} values were the same at this precision.")
        short, long = ("Shortest", "Longest") if unit == "min" else ("Lowest", "Highest")
        text += f"\n{short} · {show(low[1])} on {when(low)}\n{long} · {show(high[1])} on {when(high)}"
        span = high[1][0] - low[1][0]
        if n == 2:
            return text + f"\nThat’s a difference of {show([span])}."
        prior = mean(values[0] for _,values in rows[:-1])
        diff = rows[-1][1][0] - prior
        if show([prior]) == show(rows[-1][1]):
            return text + f"\nThe latest {noun} ({show(rows[-1][1])}) matched the earlier average after rounding."
        more, less = ("longer", "shorter") if unit == "min" else ("higher", "lower")
        subject = "Your latest night" if field == "SLEEP" else "The latest value"
        return (text + f"\n\n{subject} ({when(rows[-1])}) was {show(rows[-1][1])}, "
                f"{show([abs(diff)])} {more if diff > 0 else less} than the average of the previous "
                f"{n-1} recorded {noun}s.")

    def overview(self, fields):
        """Lead with coverage and concrete contrasts. Keep the full measure list in Sources."""
        def count(n, noun):
            return f"{n} {noun}" + ("" if n == 1 else "s")
        def duration(minutes):
            return self.daily_display("SLEEP", [minutes]) if minutes >= 1 else self.fmt("SLEEP", [minutes])
        def day_name(day):
            d = date.fromisoformat(day)
            year = f", {d.year}" if d.year != date.today().year else ""
            return f"{d.strftime('%b')} {d.day}{year}"

        daily = {f:dict(self.daily(f)) for f in fields}
        dates = set().union(*daily.values())
        lines = []
        if self.first != date.min and len(dates) < self.days:
            lines.append(f"I found records on {len(dates)} of the {self.days} days. "
                         "I left missing dates out of the averages.")
        sleep = daily.get("SLEEP", {})
        bedtime = daily.get("BEDTIME", {})
        workouts = daily.get("WORKOUT", {})
        tip = ""
        if sleep:
            lengths = [v[0] for v in sleep.values()]
            text = self.average_summary("SLEEP", list(sleep.items()))
            gap = max(lengths) - min(lengths)
            if len(lengths) > 1 and gap >= 1:
                text += (f" Your nights ranged from {duration(min(lengths))} to {duration(max(lengths))}, "
                         f"a difference of {duration(gap)}.")
            lines.append(text)
        if workouts:
            total = sum(v[0] for v in workouts.values())
            sessions = len(self.values["WORKOUT"])
            text = (f"You logged {duration(total)} of exercise in {count(sessions, 'session')} "
                    f"across {count(len(workouts), 'day')}.")
            if len(workouts) > 1:
                peak = max(v[0] for v in workouts.values())
                busiest = [d for d,v in workouts.items() if v[0] == peak]
                if len(busiest) == 1:
                    text += f" {day_name(busiest[0])} was your most active workout day at {duration(peak)}."
                elif sessions > len(workouts):
                    text += f" That works out to {duration(total/len(workouts))} per workout day."
            lines.append(text)
        common = sorted(sleep.keys() & bedtime.keys())
        if common:
            pairs = [(bedtime[d][0], sleep[d][0]) for d in common]
            n = len(pairs)
            if n >= BEDTIME_PAIRS:
                lines.append(self.describe_pairs("BEDTIME", "SLEEP", pairs))

            else:
                text = (f"In the hour before bed, you averaged {duration(mean(x for x,y in pairs))} "
                        f"on your phone across {count(n, 'night')} with both readings.")
                low, high = min(y for x,y in pairs), max(y for x,y in pairs)
                if high-low >= 1:
                    before_short = mean(x for x,y in pairs if y == low)
                    before_long = mean(x for x,y in pairs if y == high)
                    if abs(before_short-before_long) >= 1:
                        text += (f" Phone time before the shortest sleep ({duration(low)}) was "
                                 f"{duration(before_short)}, versus {duration(before_long)} before the longest "
                                 f"({duration(high)}).")
                lines.append(text)
                tip = (f"That’s too little data to tell whether you tend to sleep longer after less phone use. "
                       f"Track both for {count(BEDTIME_PAIRS-n, 'more night')} to reach the {BEDTIME_PAIRS} nights "
                       "I use for that comparison.")
        elif bedtime:
            lines.append(self.average_summary("BEDTIME", list(bedtime.items())))
            if sleep:
                tip = "Sleep and bedtime phone use were recorded on different nights, so I couldn’t compare them."
        other = [f for f in fields if f not in ("WORKOUT","SLEEP","BEDTIME")]
        if other:
            # Summarize the most frequently observed series when routine data is sparse.
            if not sleep and not workouts and not bedtime:
                focus = max(other, key=lambda f:len(daily[f]))
                lines.append(self.average_summary(focus, self.values[focus], expand=True))
                other.remove(focus)
            if other:
                names = [FIELDS[f][0].lower() for f in other]
                listing = ", ".join(names[:-1]) + " and " + names[-1] if len(names)>1 else names[0]
                lines.append("You can review " + listing + " under Sources.")
        return lines, tip

    def comparison(self, field):
        label = FIELDS[field][0]
        rows = self.daily(field)
        def show(item):
            return f"{self.daily_display(field, item[1])} on {item[0]}"
        if len(rows) == 1:
            return f"{label} · {show(rows[0])}. I need another date to compare."
        avg = self.daily_display(field, [mean(col) for col in zip(*(v for _,v in rows))])
        text = f"{label} averaged {avg} across {len(rows)} recorded dates."
        if field == "SLEEP":
            text = f"You averaged {avg} of sleep across {len(rows)} recorded nights."
        if len(rows[0][1]) == 1:
            low, high = min(rows, key=lambda r:r[1]), max(rows, key=lambda r:r[1])
            if low[1] == high[1]:
                return text + " The value was the same on every date."
            short, long = ("Shortest", "Longest") if FIELDS[field][1]=="min" else ("Lowest", "Highest")
            text += f"\n{short} · {show(low)}\n{long} · {show(high)}"
        return text

    def day_types(self, field):
        groups = defaultdict(list)
        for day, values in self.daily(field):
            groups[date.fromisoformat(day).weekday() >= 5].append(values)
        averages = {}
        lines = [FIELDS[field][0] + " · Daily averages"]
        for weekend, label in enumerate(("Weekdays", "Weekends")):
            rows = groups[weekend]
            if rows:
                averages[label] = tuple(mean(col) for col in zip(*rows))
                lines.append(f"{label} · {self.fmt(field, averages[label])} ({len(rows)} recorded dates)")
            else:
                lines.append(f"{label} · No matching dates.")
        if len(averages) == 2 and len(averages["Weekdays"]) == 1:
            gap = averages["Weekends"][0] - averages["Weekdays"][0]
            higher = "Weekends" if gap > 0 else "Weekdays"
            lines.append(f"{higher} averaged {self.fmt(field, [abs(gap)])} more." if gap else "Both averaged the same.")
        return "\n".join(lines)

    def recent(self, field, pair):
        label, unit, _ = FIELDS[field]
        rows = self.values[field]
        def show(index):
            stamp, values = rows[index]
            kind = self.kinds.get(stamp) if field == "WORKOUT" else None
            when = stamp[:16].replace("T", " ")
            return f"{kind or label} · {self.fmt(field, values)} on {when}"
        latest = "Latest " + show(-1)
        if not pair:
            return latest + "."
        if len(rows) < 2:
            return latest + ". I need a second record to compare."
        delta = [b-a for a,b in zip(rows[-2][1], rows[-1][1])]
        change = "Change · " + self.fmt(field, delta, True)
        if len(delta) == 1:
            higher, lower = ("longer", "shorter") if unit == "min" else ("higher", "lower")
            change = ("The latest was " + self.fmt(field, [abs(delta[0])]) +
                      " " + (higher if delta[0] > 0 else lower) + "." if delta[0] else "Both were the same.")
        return latest + "\nPrevious " + show(-2) + "\n" + change

    def describe(self, field, op, start, *, expand=False):
        label, _, group = FIELDS[field]
        rows = self.values[field]
        if not rows:
            return f"{label} · No matching records."
        if op == "DAILY":
            return self.comparison(field)
        if op == "DAYTYPE":
            return self.day_types(field)
        if op in ("LATEST", "PAIR"):
            return self.recent(field, op == "PAIR")
        noun = {"training":"session", "nights":"night", "scale":"day", "cuff":"sitting",
                "meals":"meal", "sugar":"reading", "phone":"night" if field == "BEDTIME" else "day"}[group]
        def count(items):
            return f"{len(items)} {noun}" + ("" if len(items) == 1 else "s")
        def result(items, fn):
            return self.fmt(field, [fn(column) for column in zip(*(v for _, v in items))])
        if op == "COMPARE":
            prior = [r for r in rows if r[0][:10] < start.isoformat()]
            recent = rows[len(prior):]
            fn = sum if group == "training" else mean
            def part(items):
                return f"{result(items, fn)} ({count(items)})" if items else "no records"
            return f"{label} · {'Total' if fn is sum else 'Average'} {part(recent)} vs {part(prior)} previously."
        if op == "COUNT":
            return f"{label} · {count(rows)}."
        if op in ("MIN", "MAX"):
            numbers = (min if op == "MIN" else max)(values for _, values in rows)
            matches = [stamp for stamp, values in rows if values == numbers]
            answer = f"{label} · {dict(MIN='Lowest', MAX='Highest')[op]} {self.fmt(field, numbers)}"
            if len(matches) == 1:
                return f"{answer} on {matches[0][:10]}."
            dates = ", ".join(t[:16].replace("T", " ") for t in matches[:8])
            return f"{answer} · {len(matches)} tied\n" + dates + ("…" if len(matches) > 8 else "")
        if op == "CHANGE":
            if len(rows) < 2:
                return f"{label} · Only {count(rows)}. I need two to measure change."
            delta = [b-a for a,b in zip(rows[0][1], rows[-1][1])]
            return f"{label} · {self.fmt(field, delta, True)} from {rows[0][0][:10]} to {rows[-1][0][:10]}."
        if op == "TOTAL" or op == "SUMMARY" and group == "training":
            return f"{label} · Total {result(rows, sum)} across {count(rows)}."
        return self.average_summary(field, rows, expand=expand)

    @staticmethod
    def next_night(x, y):
        return FIELDS[x][2] == "training" and FIELDS[y][2] == "nights"

    def relate(self, x, y):
        def daily(field):
            values = defaultdict(list)
            for t, v in self.values[field]:
                values[t[:10]].append(v[0])
            fn = sum if FIELDS[field][2] in ("training", "meals") else mean
            return {day:fn(items) for day,items in values.items()}
        a, b = daily(x), daily(y)
        if self.next_night(x, y):
            a = {(date.fromisoformat(day) + DAY).isoformat(): value for day, value in a.items()}
        days = sorted(a.keys() & b.keys())
        pairs = [(a[d], b[d]) for d in days]
        if self.next_night(x, y):
            days = [f"{date.fromisoformat(d)-DAY} → {d}" for d in days]
        return self.describe_pairs(x, y, pairs, days, following=self.next_night(x,y))

    def describe_pairs(self, x, y, pairs, days=None, *, following=False):
        n = len(pairs)
        if not pairs:
            return f"I found 0 matching dates for {FIELDS[x][0].lower()} and {FIELDS[y][0].lower()}. Try a longer period."
        if n < 4 or ("BEDTIME" in (x,y) and n < BEDTIME_PAIRS):
            def display(field, value):
                if FIELDS[field][1] == "min" and value >= 60:
                    return self.daily_display(field, [value])
                return self.fmt(field, [value])
            # Compare observed endpoints only. Average all ties at either end.
            lower, upper = min(u for u,v in pairs), max(u for u,v in pairs)
            lines = []
            if n > 1 and lower == upper:
                lines.append(f"{FIELDS[x][0]} was {display(x,lower)} on every matched date, so there’s no contrast to test.")
            elif n > 1:
                at_low = mean(v for u,v in pairs if u == lower)
                at_high = mean(v for u,v in pairs if u == upper)
                diff = at_low - at_high
                more, less = ("longer","shorter") if FIELDS[y][1] == "min" else ("higher","lower")
                change = (display(y, abs(diff)) + " " + (more if diff > 0 else less)
                          if display(y,at_low) != display(y,at_high) else "about the same")
                a, b = display(x,lower), display(x,upper)
                if FIELDS[x][2] == "training" and following:
                    comparison = f"after {a} of exercise compared with {b}"
                else:
                    comparison = f"with {a} of {FIELDS[x][0].lower()} compared with {b}" if FIELDS[x][1] == "min" else (
                        f"when {FIELDS[x][0].lower()} was {a} versus {b}")
                if y == "SLEEP" and diff and change != "about the same":
                    lines.append(f"You slept {change} {comparison}.")
                else:
                    lines.append(f"{FIELDS[y][0]} was {change} {comparison}.")
                if sum(u in (lower,upper) for u,v in pairs)>2:
                    lines.append("I averaged the readings tied at each end.")
            lines.append(f"I found {n} matching " + ("date." if n == 1 else "dates."))
            if days:
                lines.append(f"\nDate · {FIELDS[x][0]} · {FIELDS[y][0]}")
                lines.extend(f"{day} · {display(x,u)} · {display(y,v)}"
                             for day,(u,v) in reversed(list(zip(days,pairs))))
            lines.append("\nThat’s too few observations to tell whether this is a recurring pattern.")
            return "\n".join(lines)
        cut = median(u for u,v in pairs)
        low = [v for u,v in pairs if u <= cut]
        high = [v for u,v in pairs if u > cut]
        if min(len(low), len(high)) < 2:
            return "There isn’t enough variation across the matching dates to compare groups."
        return (f"On {len(low)} dates with {FIELDS[x][0].lower()} at or below {self.fmt(x,[cut])}, "
                f"{FIELDS[y][0].lower()} averaged {self.fmt(y,[mean(low)])}. "
                f"On the {len(high)} dates above that mark it averaged {self.fmt(y,[mean(high)])}. "
                "This comparison can’t establish a cause.")


def answer(plan, unit, *, explain=False):
    parsed = parse(plan)
    if not parsed or unit not in ("kg", "lb"):
        return None
    op, fields, first, start, end = parsed
    data = Data(first, end, unit)
    data.load(fields)
    overview = plan.upper().split()[-1] == "OVERVIEW"
    if overview:
        fields = [f for f in fields if data.values[f]]
    period = f"{start} to {end}" if start != end else str(end)
    if first == date.min:
        stamps = [stamp[:10] for f in fields for stamp,_ in data.values[f]]
        period = f"{min(stamps)} to {max(stamps)}" if stamps else "Available history"
    if op == "COMPARE":
        period += f" vs {first} to {start-DAY}"
    details = [period, "Checked " + ", ".join(data.sources)]
    lines = []
    if op == "RELATE":
        lines.append(data.relate(*fields))
        details.append("I matched each workout date to the following wake date." if data.next_night(*fields)
                       else "I matched calendar dates. Nights use wake dates.")
        details.append("Workouts use daily totals. Other values use daily averages. Missing dates are excluded.")
    for f in fields:
        if op != "RELATE":
            lines.append(data.describe(f, op, start, expand=len(fields)==1))
        rows = data.values[f]
        details.append(f"\n{FIELDS[f][0]} · {len(rows)} records")
        if op in ("DAILY", "DAYTYPE"):
            if op == "DAYTYPE":
                details.append("Weekend means Saturday and Sunday. Nights use wake dates. Missing dates are excluded.")
            details.append("Daily totals" if FIELDS[f][2]=="training" else "Average per recorded date")
            for stamp, values in reversed(data.daily(f)):
                details.append(stamp + " · " + data.daily_display(f, values))
            continue
        for stamp, values in reversed(rows[-30:]):
            details.append(stamp[:16].replace("T", " ") + " · " + data.fmt(f, values))
        if len(rows) > 30:
            details.append("Showing the latest 30 records.")
    if op == "DAILY" and first == date.min and "SLEEP" in fields and "Imported sleep and recovery" not in data.sources:
        # Imported totals can include naps. Show additional dates as a separate series.
        known = {day for day,_ in data.daily("SLEEP")}
        with queries._db() as db:
            imported = queries.health.nights(db, 0)
        extra = Data(first, end, unit)
        for row in imported:
            if row["date"] not in known and row.get("slept_hours") is not None:
                extra.add("SLEEP", row["date"], row["slept_hours"] * 60)
        if extra.values["SLEEP"]:
            lines.append("Imported sleep (includes naps) · " + extra.comparison("SLEEP"))
            details.append("\nAdditional imported dates · Includes naps")
            for stamp, values in reversed(extra.daily("SLEEP")):
                details.append(stamp + " · " + extra.daily_display("SLEEP", values))
            period = "All recorded dates"
    if not lines:
        lines = ["I couldn’t find records for a check-in in this period."]
    tip = ""
    if overview and fields:
        details[2:2] = ["", *lines, "Nightly readings are matched by wake date. Exercise is totaled by start date."]
        lines, tip = data.overview(fields)
    elif op == "RELATE":
        if data.next_night(*fields):
            tip = "I paired each workout date with the following wake date."
    elif not any(data.values[f] for f in fields):
        tip = "Try a longer period or check whether your devices have synced."
    elif op == "DAILY" and "SLEEP" in fields and len(data.daily("SLEEP")) > 1:
        rows = data.daily("SLEEP")
        span = round(max(v[0] for _,v in rows) - min(v[0] for _,v in rows))
        if span:
            tip = ("The difference was " + data.daily_display("SLEEP", [span]) +
                   ". Check the shortest night for recording gaps before comparing your routines.")
    elif op in ("SUMMARY","AVERAGE") and fields == ["SLEEP"]:
        nights = data.daily("SLEEP")
        if len(nights) < 4:
            tip = "That’s too few nights to establish your usual pattern. Try a longer period to see how these nights compare."
        elif min(v[0] for _,v in nights) < median(v[0] for _,v in nights):
            tip = "Check the shortest night for gaps in tracking before comparing your routines."
    elif op == "SUMMARY":
        if "BEDTIME" in fields and (records := data.values["BEDTIME"]):
            mins = min(10, round(median(v[0] for _,v in records)))
            if mins:
                tip = f"Try setting your phone aside {mins} min earlier for a week, then compare your bedtime screen time."
        training = next((f for f in fields if FIELDS[f][2] == "training" and data.values[f]), None)
        if not tip and training:
            when = data.values[training][-1][0][11:16]
            tip = f"Your last session in this period started at {when}. If it fit your schedule, reserve that time again."
        if not tip and "SLEEP" in fields and len(data.values["SLEEP"]) > 1:
            shortest = min(data.values["SLEEP"], key=lambda r:r[1])
            tip = (f"Your shortest recorded sleep ended on {shortest[0][:10]}. "
                   "Check the overnight recording for gaps before comparing that night with your usual routine.")
    result = dict(text="\n\n".join(lines + data.warnings), tip=tip, details="\n".join(details),
                title=("By date" if op=="DAILY" else "Sources") + f" · {period}", context=" ".join(plan.upper().replace(",", " ").split()))
    if explain and op in ("SUMMARY","AVERAGE","TOTAL","DAILY","CHANGE","RELATE"):
        from bodyreadout.ask_explain import calculation_frame
        result["basis"] = calculation_frame(data,fields,op)
    return result
