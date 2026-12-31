"""Replayable, read-only row operations over a frozen set of daily columns."""
from datetime import date
import operator

from bodyreadout import ask_formula
from bodyreadout import ask_records
from bodyreadout.ask_tools import DAY, FIELDS

RANK = {"MIN": min, "MAX": max}
MATH = {"GAP": lambda x, y: abs(x-y), "SUBTRACT": operator.sub, "ADD": operator.add}
PREDICATES = {**ask_records.PREDICATES, "AT_LEAST": ("≥", operator.ge), "AT_MOST": ("≤", operator.le)}
RESULT = "RESULT"


def label(field):
    return FIELDS[field][0].removesuffix(" per meal")


def wake(field):
    return FIELDS[field][2] == "nights" or field == "BEDTIME"


def program(plan):
    """Also accept plans saved by the original single-operation planner."""
    if "steps" in plan:
        return plan["steps"]
    steps = [["JOIN", *plan["fields"]]]
    if plan.get("where"):
        steps.append(["FILTER", *plan["where"]])
    if plan["op"] in RANK:
        steps.append([plan["op"], plan["key"]])
    return steps


def validate(plan):
    """Type check the entire program before asking a reader for anything."""
    fields = plan["fields"]
    available = set()
    can_exclude = False
    for kind, *args in program(plan):
        if kind == "JOIN":
            if not args or available.intersection(args) or not set(args) <= set(fields):
                raise ValueError
            available.update(args)
            can_exclude = False
        elif kind == "KEEP":
            dates, = args
            if not available or not isinstance(dates, list) or not all(isinstance(d,str) for d in dates):
                raise ValueError
            can_exclude = False
        elif kind == "CALC":
            op, x, y = args
            if (op not in MATH or x == y or not {x,y} <= available or RESULT in (x,y)
                    or FIELDS[x][1] != FIELDS[y][1] or FIELDS[x][2] == "cuff"):
                raise ValueError
            available.add(RESULT)
        elif kind == "FORMULA":
            if not available:
                raise ValueError
            available.add(RESULT)
            can_exclude = False
        elif kind == "FILTER" or kind in RANK:
            key = args[0]
            if key not in available or (key != RESULT and FIELDS[key][2] == "cuff"):
                raise ValueError
            if kind == "FILTER":
                _, test, value = args
                if test not in PREDICATES or not ask_records.numeric(value):
                    raise ValueError
            elif len(args) != 1:
                raise ValueError
            can_exclude = kind in RANK
        elif kind == "EXCLUDE" and can_exclude and not args:
            can_exclude = False
        else:
            raise ValueError
    schema = ask_formula.schema(program(plan))
    if plan["op"] == "FORMULA":
        source, percent = plan["summary"]
        expr = ask_formula.Formula(source, schema)
        if expr.daily or type(percent) is not bool or percent and expr.unit:
            raise ValueError
    if not set(fields) <= available or not set(plan.get("output", fields)) <= available:
        raise ValueError
    if plan["op"] in RANK and program(plan)[-1] != [plan["op"], plan["key"]]:
        raise ValueError
    if plan.get("next") and (all(map(wake, fields)) or not any(map(wake, fields))):
        raise ValueError


def execute(table, plan):
    """Join in request order. Extending a ranked result must never promote a runner-up."""
    columns = table["columns"]
    rows = None
    eligible = {}
    before = {}
    steps = program(plan)
    for i, (kind, *args) in enumerate(steps):
        if kind == "JOIN":
            if rows is None:
                days = set().union(*(columns[f] for f in args if not plan.get("next") or not wake(f)))
                rows = {d:{} for d in sorted(days)}
            matched = {}
            for day, row in rows.items():
                following = (date.fromisoformat(day) + DAY).isoformat() if plan.get("next") else day
                extra = {f:columns[f].get(following if wake(f) else day) for f in args}
                if all(v is not None for v in extra.values()):
                    matched[day] = {**row, **extra}
            rows = matched
        elif kind == "KEEP":
            keep = set(args[0])
            rows = {d:r for d,r in rows.items() if d in keep}
        elif kind == "CALC":
            op, x, y = args
            for row in rows.values():
                value = MATH[op](row[x][0], row[y][0])
                if not ask_records.numeric(value):
                    raise ValueError
                row[RESULT] = [value]
        elif kind == "FORMULA":
            formula = ask_formula.Formula(args[0], ask_formula.schema(steps[:i]))
            values = formula.calculate(rows)
            rows = {day:{**row, RESULT:[value]} for (day,row),value in zip(rows.items(), values)}
        elif kind == "FILTER":
            field, test, value = args
            compare = PREDICATES[test][1]
            rows = {d:r for d,r in rows.items() if compare(r[field][0], value)}
        elif kind in RANK:
            eligible = rows
            key, = args
            if rows:
                target = RANK[kind](r[key][0] for r in rows.values())
                rows = {d:r for d,r in rows.items() if r[key][0] == target}
        elif kind == "EXCLUDE":
            before = eligible
            rows = {d:r for d,r in before.items() if d not in rows}
        else:
            raise ValueError
    return rows, eligible, before
