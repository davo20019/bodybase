"""Independent constraints from the original request. No observations or model prose."""
import re

from bodyreadout import ask_tools
from bodyreadout import ask_formula
from bodyreadout.ask_table import PREDICATES, RANK, RESULT, label, program, wake
from bodyreadout.ask_tools import FIELDS


# A noun can be part of another measurement's name. Match complete spans first.
ALIASES = {
    "SLEEP": ("sleep duration", "sleep minutes", "time asleep", "sleeping", "slept", "asleep"),
    "PULSE": ("overnight heart rate",), "WEIGHT": ("weigh in", "weighed"),
    "BEDTIME": ("phone use before bed", "phone use in the hour before bed", "phone use before sleep",
                "screen time before sleep", "screen time before bed", "bedtime screen time", "bedtime phone use"),
    "SCREEN": ("screen time", "screen minutes", "full day of phone use"),
    "WORKOUT": ("exercise",), "FASTING": ("fasting glucose",),
}


def mentions(text):
    names = {}
    for f in FIELDS:
        for name in (label(f).lower(), f.lower().replace("_", " "), *ALIASES.get(f, ())):
            names[name.replace("-", " ")] = f
    pattern = r"\b(" + "|".join(map(re.escape, sorted(names, key=len, reverse=True))) + r")s?\b"
    return [(m.start(), m.end(), names[m[1]]) for m in re.finditer(pattern, text.replace("-", " "))]


COMPARATORS = {
    "AT_LEAST": r"at least|no less than|>=", "AT_MOST": r"at most|no more than|<=",
    "ABOVE": r"above|over|more than|greater than|longer than|higher than|>",
    "BELOW": r"below|under|less than|fewer than|shorter than|lower than|<",
    "EQUAL": r"exactly|equal to|=",
}
UNITS = {"min":"min", "minute":"min", "hr":"min", "hour":"min", "lb":"lb", "pound":"lb",
         "kg":"kg", "kilogram":"kg", "g":"g", "gram":"g", "kcal":"kcal", "bpm":"bpm",
         "ms":"ms", "mg/dl":"mg/dL"}


def number(text):
    matches = list(re.finditer(r"(?<![\w.])[+-]?\d+(?:\.\d+)?(?!\w)", text))
    if len(matches) != 1:
        raise ValueError
    match, = matches
    value = float(match[0])
    left, right = text[:match.start()], text[match.end():]
    comparison = next((key for key, pattern in COMPARATORS.items()
                       if re.search(r"(?:\b|(?=[<>=]))(?:" + pattern + r")\s*$", left)), None)
    suffix = re.match(r"\s*([a-z/]+)", right)
    word = suffix[1] if suffix else ""
    word = word if word in UNITS else word.removesuffix("s")
    if word in ("hr", "hour"):
        value *= 60
    if word in ("second", "sec", "oz", "ounce", "mmol/l", "mile", "km", "mmhg"):
        raise ValueError
    # Restrict the candidate column to the clause containing the threshold.
    clause = next(c for c in re.split(r"\b(?:and|but|then|while)\b|[,;]", text) if re.search(r"\d", c))
    fields = {f for _,_,f in mentions(clause)}
    return comparison, value, UNITS.get(word), next(iter(fields)) if len(fields)==1 else None


class Request:
    def __init__(self, question):
        text = self.text = ask_tools._PERIOD.sub("", question.lower())
        self.period, self.time_only = ask_tools.scope(question)
        self.fields = list(dict.fromkeys(f for _,_,f in mentions(text)))
        self.formula = ask_formula.requested(text)
        self.result = bool(re.search(r"\b(?:results?|ratios?|percentages?|calculated values?|computed values?)\b", text)
                           or re.search(r"\b(?:those|these|previous|that|each) values?\b", text))
        self.numeric = bool(re.search(r"\d", text))
        self.replace = bool(re.search(r"\b(?:replace|instead|change (?:that|the) filter)\b", text))
        self.exclude = bool(re.search(r"\b(?:exclud\w*|omit\w*|remov\w*|without|leav\w* .*?out|drop\w*)\b", text))
        self.extend = bool(re.search(r"\b(?:add(?! up)|include|append|extend|another column)\b", text))
        self.reference = bool(re.search(r"\b(?:those|these|same|that (?:day|night|date|row|filter)|"
                                        r"both|the table|the results|of them|remaining|instead)\b", text))
        self.after = bool(re.search(r"\b(?:following|next|subsequent) (?:morning|day|night|wake|date)", text))
        self.same = bool(re.search(r"\bsame (?:calendar )?(?:day|date)\b", text))
        self.rank = None
        if re.search(r"\b(?:largest|highest|biggest|greatest|longest|maximum|most)\b", text):
            self.rank = "MAX"
        elif re.search(r"\b(?:smallest|lowest|shortest|minimum|least)\b", text):
            self.rank = "MIN"
        if re.search(r"\bat (?:most|least)\b", text):
            self.rank = None
        self.rank_key = None
        if self.rank:
            phrase = re.split(r"\b(?:largest|highest|biggest|greatest|longest|maximum|most|"
                              r"smallest|lowest|shortest|minimum|least)\b", text, maxsplit=1)[-1]
            candidates = mentions(phrase)
            if candidates and candidates[0][0] <= 2:
                self.rank_key = candidates[0][2]
        self.math = None
        if re.search(r"\b(?:absolute difference|gap|apart)\b", text):
            self.math = "GAP"
        elif re.search(r"\b(?:minus|subtract\w*)\b", text):
            self.math = "SUBTRACT"
        elif re.search(r"\bdifference\b", text) and not self.exclude:
            self.math = "GAP"
        elif re.search(r"\b(?:plus|combined duration|sum of both)\b", text):
            self.math = "ADD"
        self.operation = self.rank
        if not self.rank or self.exclude:
            if re.search(r"\b(?:average|mean)\b", text):
                self.operation = "MEAN"
            elif re.search(r"\b(?:how many|count)\b", text):
                self.operation = "COUNT"
            elif re.search(r"\b(?:list|table|columns|each (?:\w+ )?date|per date|alongside|side by side)\b", text):
                self.operation = "LIST"
            elif self.exclude and re.search(r"\b(?:total|sum)\b", text):
                self.operation = "TOTAL"

    def arithmetic(self, fields, method):
        operands = self.fields or fields
        if len(operands) != 2:
            raise ValueError
        x, y = operands
        if method == "SUBTRACT" and re.search(r"\bsubtract\w*\b.*\bfrom\b", self.text):
            x, y = y, x
        return ["CALC", method, x, y]

    def check(self, plan, previous, unit):
        """Check the resolved program, including inherited constraints, before execution."""
        steps = program(plan)
        if self.period and self.period != plan["period"]:
            raise ValueError
        if self.time_only:
            if previous is None or plan != dict(previous, period=self.period):
                raise ValueError
            return
        if not set(self.fields) <= set(plan["fields"]):
            raise ValueError
        if previous:
            if not self.period and plan["period"] != previous["period"]:
                raise ValueError
            inherited = program(previous)
            if "steps" not in previous and len(steps) > len(inherited) and steps[len(inherited)][0] == "KEEP":
                inherited = [*inherited, steps[len(inherited)]]
            if self.replace and self.numeric and not self.formula:
                inherited = [s for s in inherited if s[0] != "FILTER"]
            if steps[:len(inherited)] != inherited:
                raise ValueError
            steps = steps[len(inherited):]
        elif self.exclude:
            raise ValueError
        if self.same and plan.get("next") or self.after and not plan.get("next"):
            raise ValueError
        index = next((i for i,step in enumerate(steps) if step[0] == "FORMULA"), None)
        generated = steps[index][1:] if index is not None else plan.get("summary")
        if generated:
            if self.exclude:
                raise ValueError
            prior = program(plan)
            if index is not None:
                prior = prior[:len(prior)-len(steps)+index]
            expr, percent = ask_formula.proposal(generated[0], ask_formula.schema(prior), self)
            if (percent != generated[1] or expr.daily != (plan["op"] != "FORMULA") or
                    self.rank and (plan["op"] != self.rank or plan.get("key") != RESULT)):
                raise ValueError
            return
        if self.operation and self.operation != plan["op"]:
            raise ValueError
        if self.math and self.arithmetic(plan["fields"], self.math) not in steps:
            raise ValueError
        if self.exclude and ["EXCLUDE"] not in steps:
            raise ValueError
        if self.numeric:
            test, value, given, field = number(self.text)
            predicates = [s for s in steps if s[0] == "FILTER"]
            if len(predicates) != 1:
                raise ValueError
            _, key, comparison, actual = predicates[0]
            if ((field and key != field) or (test and comparison != test) or actual != value
                    or (given and given != (FIELDS[key][1] or unit))):
                raise ValueError
        if plan["op"] in RANK:
            key = RESULT if self.math else self.rank_key
            if key and plan["key"] != key:
                raise ValueError


def review(plan, previous):
    """Describe only operations and column names. Never include rows or saved thresholds."""
    lines = []
    if previous:
        lines.append("Previous table: " + ", ".join(map(label, previous["fields"])))
    steps = program(plan)
    for step in steps:
        kind, *args = step
        if kind == "JOIN":
            lines.append("Match dates with " + ", ".join(map(label, args)))
        elif kind == "CALC":
            method, x, y = args
            lines.append("Computed column: " + method + " of " + label(x) + " and " + label(y))
        elif kind == "FORMULA":
            lines.append("Computed column: " + args[0])
        elif kind == "KEEP":
            lines.append("Only previously selected dates")
        elif kind == "FILTER":
            lines.append("Filter " + label(args[0]) + " " + PREDICATES[args[1]][0] + " threshold")
        elif kind in RANK:
            lines.append(kind + " of " + ("computed column" if args[0] == RESULT else label(args[0])))
        elif kind == "EXCLUDE":
            lines.append("Remove the ranked dates from the prior set")
    period = plan["period"]
    if period.isdecimal():
        period += " days"
    lines.append("Period: " + period)
    if any(map(wake, plan["fields"])) and not all(map(wake, plan["fields"])):
        lines.append("Following wake date" if plan.get("next") else "Same calendar date")
    output = ["computed column" if f == RESULT else label(f) for f in plan.get("output", [])]
    lines.append("Return " + (plan["summary"][0] if plan["op"] == "FORMULA" else
                             plan["op"] + " " + ", ".join(output)))
    return ("Check the proposed calculation against the user's request in context. "
            "Answer with one label only. OK = answers the request. FIELDS = missing or wrong measurement. "
            "ACTION = wrong calculation or filter. SCOPE = wrong dates or lost previous selection.\n"
            "Proposed calculation:\n" + "\n".join(lines[-12:]) + "\n")
