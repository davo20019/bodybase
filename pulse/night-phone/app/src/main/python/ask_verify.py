"""Independent intent check. Only a parsed calculation or a new source request can leave this stage."""
import re

from bodyreadout import ask_tools

OPERATIONS = """Determine the operation the user needs. Reply with only the single best label below. Look at the latest question, not what an earlier answer did.
TOTAL = sum
AVERAGE = mean per day or observation
COUNT = number of records
MIN = smallest
MAX = largest
CHANGE = change from start to end within a period
LATEST = one most recent record
PAIR = difference between two most recent observations, latest vs previous one
DAYTYPE = weekends vs weekdays
COMPARE = two consecutive date ranges only
RELATE = relationship between two measures
DAILY = each date separately
KEEP = only changing the time range
OTHER = different request
"""


def prompt(question, previous, state, plan):
    # Don't show the proposed operation to the second pass. Nano tends to echo it.
    state["review"] = "operation"
    state["proposed"] = plan
    return dict(prompt=OPERATIONS + topic(previous) + "Question: " + question + "\nLabel:", state=state)


def topic(previous):
    return "Previous topic: " + previous + "\n" if previous else ""


def measurement(question, previous, state):
    state["review"] = "field"
    codes = "\n".join(k+" = "+v[0] for k,v in ask_tools.FIELDS.items())
    return dict(prompt="Identify the measurement needed. Return its exact code, SAME if continuing "
                "without naming a measure or OTHER if unrelated.\n" + codes + "\n" + topic(previous) +
                "Question: " + question + "\nCode:", state=state)


def decision(question, previous, raw, state):
    stage = state.pop("review")
    plan = state["proposed"]
    proposed = ask_tools.parse(plan)
    prior = ask_tools.parse(previous)
    period, only_time = ask_tools.scope(question)
    label = raw.strip().upper().rstrip(".")
    if only_time and prior:
        return dict(plan=ask_tools.resolve("", question, previous))
    if stage == "operation":
        if label == "KEEP" and prior:
            return dict(plan=ask_tools.resolve(previous, question, previous))
        if label not in ask_tools.OPERATIONS:
            return dict(plan=plan) if plan else None
        # SUMMARY and DAILY include multiple statistics. A specific validated
        # calculation takes precedence over the reviewer's broader suggestion.
        if proposed and label in ("DAILY", "SUMMARY") and proposed[0] not in ("DAILY", "SUMMARY", "COMPARE"):
            label = proposed[0]
        state["operation"] = label
        if proposed:
            fields = proposed[1]
        elif prior:
            state["review"] = "continuation"
            names = ", ".join(ask_tools.FIELDS[f][0] for f in prior[1])
            return dict(prompt="Is the new question continuing the previous topic or switching to a different "
                        "measurement? Answer SAME or NEW.\nPrevious topic: " + names +
                        "\nQuestion: " + question + "\nAnswer:", state=state)
        else:
            return measurement(question, previous, state)
    elif label == "SAME" and prior:
        fields = prior[1]
    elif stage == "continuation":
        return measurement(question, previous, state)
    elif stage == "field" and label in ask_tools.FIELDS:
        state.update(field=label, review="unit")
        return dict(prompt="What unit of measurement is requested? Answer with one label only.\n"
                    "TIME, DISTANCE, SPEED, ENERGY, WEIGHT, PRESSURE, PULSE, GLUCOSE, OTHER, UNKNOWN\n"
                    "Question: " + question + "\nUnit:", state=state)
    elif stage == "unit":
        field = state["field"]
        units = {"TIME":"min", "DISTANCE":"mi", "SPEED":"mph", "ENERGY":"kcal", "WEIGHT":"",
                 "PRESSURE":"mmHg", "PULSE":"bpm", "GLUCOSE":"mg/dL"}
        if label in units and units[label] != ask_tools.FIELDS[field][1]:
            return None
        fields = [field]
    else:
        return None
    op = state["operation"]
    if not period and prior and set(fields) == set(prior[1]):
        period = previous.split()[1]
    if not period:
        period = "ALL" if op in ("LATEST", "PAIR") else (plan.split()[1] if proposed else "14")
    candidate = " ".join([op, period, *fields])
    if ask_tools.parse(candidate):
        return dict(plan=candidate)
    # An unsupported projection needs reader discovery, never silently drop a field.
    return None


def answer_type(question):
    # Plan the form of the retry without exposing the rejected answer or the records.
    return ("Which type of answer does this question require? Return only one label.\n"
            "PRESENCE = whether a specific item appears in a record\nVALUE = a quantity or count\n"
            "COMPARISON = a difference or change\nOTHER = anything else\nQuestion: " + question + "\nLabel:")


def rephrase(question, shape):
    if shape.strip().upper() == "PRESENCE":
        return ("Rewrite one question about the records. Keep the same subject, request and dates. "
                "If asking whether something exists, ask 'Is ... listed by name ...?' Otherwise just simplify "
                "the wording. No answer.\nOriginal question: " + question + "\nRephrased question:")
    return ("Paraphrase the user's question to ask precisely what the records show. Keep the same meaning, "
            "subject, time range and quantity. Don't introduce any new details. Output one question only.\n"
            "Original: " + question + "\nParaphrase:")


def checked_question(question, raw):
    """A paraphrase can guide generation. It is never a tool call or an approval."""
    candidate = raw.strip().strip('"“”').strip()
    if (not candidate.endswith("?") or candidate.count("?") != 1 or len(candidate) > 512
            or not candidate.isprintable() or any(c in candidate for c in "{}[]`")
            or re.match(r"(?:TOOL|PLAN|ANSWER|ASK|PASS|REWRITE|MORE)\b", candidate)):
        return None
    def words(text):
        return re.findall(r"\w+", text.casefold())
    if not words(candidate) or words(candidate) == words(question):
        return None
    if re.findall(r"\d+(?:\.\d+)?", candidate) != re.findall(r"\d+(?:\.\d+)?", question):
        return None
    if ask_tools.scope(question)[0] != ask_tools.scope(candidate)[0]:
        return None
    return candidate

def item_prompt(question):
    return ("Which specific item does the user want to find? Copy only the exact item name from the question. "
            "Omit articles, punctuation and explanation. If no single item, return NONE.\n"
            "Question: " + question + "\nItem:")


def missing_name(question, query, raw, history):
    """Only an exact shared phrase can be searched. Absence is scoped to the previews."""
    item = raw.strip().strip('"“”')
    if not re.fullmatch(r"[\w-]+(?: [\w-]+){0,5}", item) or len(item) > 80:
        return None
    if item.upper() == "NONE" or re.search(r"\b(and|or)\b", item, re.I):
        return None
    def contains(text):
        words = " ".join(re.findall(r"[^\W_]+", text.casefold()))
        key = " ".join(re.findall(r"[^\W_]+", item.casefold()))
        return bool(key) and (" " + key + " ") in (" " + words + " ")
    if not contains(question) or not contains(query):
        return None
    if any(contains(row["result"]) for row in history):
        return None
    return item
