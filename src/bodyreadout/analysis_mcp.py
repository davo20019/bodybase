"""Read-only MCP adapters shared by the phone, desktop and desktop copy.

Build the catalog from the individual readers actually granted to a client,
including older pairings with an incomplete set of readers in a group.
"""
from datetime import date
from statistics import mean

from . import ask_formula, ask_table, ask_tools, cardiac, daily, latest, rhythm

READERS = {
    "nights": {"pulse_nights", "sleep_and_recovery"},
    "training": {"list_workouts"}, "phone": {"phone_use"},
    "scale": {"body_weight"}, "cuff": {"blood_pressure"},
    "sugar": {"blood_sugar"}, "meals": {"meal_glucose"},
}
PERIODS = "Use a number of days including today, ALL, YESTERDAY, THISWEEK, LASTWEEK, THISMONTH or LASTMONTH."


def latest_blood_sugar() -> str:
    """Newest blood sugar reading, or empty if none."""
    return latest.blood_sugar()


def latest_blood_pressure() -> str:
    """Newest blood pressure reading, or empty if none."""
    return latest.blood_pressure()


def latest_body_weight() -> str:
    """Newest weigh-in, or empty if none."""
    return latest.body_weight()


LATEST = {"bodyreadout://latest/blood_sugar": latest_blood_sugar,
          "bodyreadout://latest/blood_pressure": latest_blood_pressure,
          "bodyreadout://latest/weight": latest_body_weight}


def daily_plan(fields, period, steps, summary, alignment):
    """Compile the public step syntax. No model-supplied tables, memory or code."""
    names = fields.upper().replace(",", " ").split()
    if (not names or alignment not in ("same", "next") or len(period.split()) != 1
            or not isinstance(steps, list) or any(type(s) is not str for s in steps)
            or sum(len(s) + 1 for s in steps) > 4096):
        raise ValueError("Check fields, period, steps and alignment.")
    program = [["JOIN", *names]]
    plan = dict(fields=names, period=period.upper().strip(), steps=program,
                matched=True, op="LIST", next=alignment == "next")
    if alignment == "next" and all(f in ask_tools.FIELDS and ask_table.wake(f) for f in names):
        raise ValueError("Include a daytime field in the initial join.")
    for step in steps:
        kind, *args = step.upper().split()
        if kind == "JOIN":
            names.extend(args)
        elif kind == "FILTER":
            field, test, value = args
            args = [field, test, float(value)]
        elif kind == "KEEP":
            args = [[date.fromisoformat(d).isoformat() for d in args]]
        elif kind == "FORMULA":
            args = [" ".join(args), False]
        elif kind not in {"MIN", "MAX", "EXCLUDE", "CALC"}:
            raise ValueError("Unknown daily step.")
        program.append([kind, *args])
    if summary:
        op = summary.strip().upper()
        if op in {"MEAN", "TOTAL", "COUNT", "GROUP"}:
            plan["op"] = op
        else:
            plan.update(op="FORMULA", summary=[op, False])
    return plan


def measurements(plan, unit):
    """Run the shared numeric operations without entering the phone's answer writer."""
    start, end = daily.window(plan)
    fields, steps = plan["fields"], plan["steps"]
    table = daily.snapshot(ask_tools.Data(start, end, unit), fields)
    rows, _, _ = ask_table.execute(table, plan)
    schema = ask_formula.schema(steps)
    units = {name: ask_tools.FIELDS[name][1] or unit for name in fields}
    if ask_table.RESULT in schema:
        units[ask_table.RESULT] = schema[ask_table.RESULT].replace("weight", unit)
    # Return only the selected dates. No chat history, draft response or hidden columns.
    result = dict(bounds=[start.isoformat() if start != date.min else None, end.isoformat()],
                  sources=table["sources"], warnings=table["warnings"], count=len(rows),
                  rows=rows, units=units, alignment="next" if plan["next"] else "same")
    op = plan["op"]
    if op == "FORMULA":
        expr = ask_formula.Formula(plan["summary"][0], schema)
        result.update(value=expr.calculate(rows), unit=expr.unit.replace("weight", unit))
    elif op == "COUNT":
        result["value"] = len(rows)
    elif op in {"MEAN", "TOTAL", "GROUP"}:
        def aggregate(selected):
            fn = sum if op == "TOTAL" else mean
            if not selected:
                return {}
            return {f: [fn(col) for col in zip(*(row[f] for row in selected))] for f in fields}

        if op == "GROUP":
            result["summary"] = {
                name: aggregate([row for d, row in rows.items()
                                 if (date.fromisoformat(d).weekday() >= 5) == weekend])
                for weekend, name in ((False, "weekdays"), (True, "weekends"))}
        else:
            result["summary"] = aggregate(list(rows.values()))
    return result


def tools(readers, approved=None):
    """Scope calculations and event windows to the actual approved readers."""
    from . import cuff
    context = cardiac.context_tools(readers) + rhythm.tools(readers) + cuff.tools(readers, approved)
    allowed = {f for f, (_, _, group) in ask_tools.FIELDS.items() if READERS[group] <= readers.keys()}
    if not allowed:
        return context
    fields = ", ".join(f"{f} ({name}, {unit or 'weight unit'})"
                       for f, (name, unit, _) in ask_tools.FIELDS.items() if f in allowed)

    def analyze_daily(fields: str, period: str = "14", steps: list[str] | None = None,
                      summary: str = "", alignment: str = "same", unit: str = "kg") -> dict:
        """Join space-separated fields on recorded dates, excluding missing data. Nights use
        wake dates. alignment 'next' matches daytime to the next wake date. Weight in kg or lb.
        Optional ordered steps are strings: JOIN FIELD, KEEP YYYY-MM-DD [...], FILTER FIELD
        ABOVE|BELOW|EQUAL|AT_LEAST|AT_MOST number, MIN FIELD or MAX FIELD (all ties),
        EXCLUDE (invert last rank), FORMULA expression (daily column named RESULT).
        Expressions support + - * / parentheses, ABS, SQRT, MEAN, MEDIAN, SUM, MIN, MAX,
        COUNT, STDEV (population). Summary accepts a scalar expression, COUNT, MEAN, TOTAL
        or GROUP (weekday and weekend means). Each call reads fresh records. Workouts and
        nutrients are daily totals, other fields daily means. Values are single-element arrays
        or systolic/diastolic pairs. Summary aggregates cover the selected input fields.
        A scalar expression can also reference RESULT."""
        plan = daily_plan(fields, period, [] if steps is None else steps, summary, alignment)
        if unit not in ("kg", "lb") or not set(plan["fields"]) <= allowed:
            raise ValueError("Choose only permitted fields.")
        try:
            return measurements(plan, unit)
        except ask_formula.Undefined:
            return {"undefined": True, "reason": "Check for zero divisors or insufficient data."}

    analyze_daily.__doc__ += "\n" + PERIODS + " Fields: " + fields
    return (analyze_daily,) + context
