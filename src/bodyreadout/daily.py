"""Read-only daily tables. The model names fields and operations, never data or code."""
from datetime import date
from statistics import mean

from . import ask_formula, ask_tools
from .ask_table import PREDICATES, RANK, RESULT, execute, label, program, validate
from .ask_tools import DAY, FIELDS, Data

OPS = {"FORMULA", "COUNT", "LIST", "MIN", "MAX", "TOTAL", "MEAN", "RELATE", "GROUP"}


def window(plan):
    fields = plan["fields"]
    parsed = ask_tools.parse("DAILY " + plan["period"] + " " + " ".join(fields))
    if not parsed or parsed[1] != fields or plan["op"] not in OPS:
        raise ValueError
    validate(plan)
    output = plan.get("output", fields)
    if not output or len(set(output)) != len(output):
        raise ValueError
    if plan["op"] == "TOTAL":
        for f in output:
            if f != RESULT and not ask_tools.parse("TOTAL 1 " + f):
                raise ValueError
    if plan["op"] == "RELATE" and (len(fields) != 2 or any(FIELDS[f][2] == "cuff" for f in fields)):
        raise ValueError
    return parsed[3:]


def snapshot(data, fields):
    # Reduce before joining so multiple events on each side never multiply each other.
    data.load(fields)
    columns = {}
    for f in fields:
        if FIELDS[f][2] == "meals":
            totals = {}
            for stamp, (value,) in data.values[f]:
                totals[stamp[:10]] = [totals.get(stamp[:10], [0])[0] + value]
            columns[f] = totals
        else:
            columns[f] = dict(data.daily(f))
    return dict(columns=columns, sources=data.sources, warnings=data.warnings, unit=data.unit)


def analyze(plan, unit, memory=None):
    """Apply a validated operation to a fresh table or the current chat's selection."""
    start, end = window(plan)
    fields, op = plan["fields"], plan["op"]
    if unit not in ("kg", "lb"):
        raise ValueError
    reuse = (memory and memory["plan"]["period"] == plan["period"] and
             set(memory["plan"]["fields"]) <= set(fields) and memory["table"]["unit"] == unit)
    # A relative period such as "last week" may now mean different dates.
    # Keep the actual bounds with the rows until the user requests a time window.
    if reuse:
        table = memory["table"]
        if "bounds" in table:
            start, end = map(date.fromisoformat, table["bounds"])
    data = Data(start, end, unit)
    if not reuse:
        table = snapshot(data, fields)
        table["bounds"] = [start.isoformat(), end.isoformat()]
    else:
        missing = [f for f in fields if f not in table["columns"]]
        if missing:
            more = snapshot(data, missing)
            table = dict(table, columns={**table["columns"], **more["columns"]})
            for key in ("sources", "warnings"):
                table[key] = list(dict.fromkeys([*table[key], *more[key]]))
    columns = table["columns"]
    steps = program(plan)
    rows, eligible, before = execute(table, plan)
    aggregate = op in {"TOTAL", "MEAN", "GROUP"}
    separate = aggregate and not plan.get("matched") and len(steps) == 1
    output = plan.get("output", fields)
    display = list(fields)
    names_by_field = {f:label(f) for f in fields}
    formats = {f:f for f in fields}
    def calculated(values, u, signed=False):
        suffix = u.replace("weight", unit)
        value = format(values[0], "+.5g" if signed else ".5g")
        return value + ((" " if suffix != "%" else "") + suffix if suffix else "")

    def fmt(f, values, signed=False):
        if f == RESULT and RESULT not in formats:
            return calculated(values, result_unit, signed)
        return data.fmt(formats[f], values, signed=signed)

    period = f"{start} to {end}"
    if start == date.min:
        days = set().union(*columns.values())
        period = f"{min(days)} to {max(days)}" if days else "Available history"
    names = " and ".join(map(label, fields))
    alignment = ("I matched each date to the following wake date." if plan.get("next")
                 else "I matched calendar dates. Nights use wake dates.")
    details = [period, "Checked " + ", ".join(table["sources"]),
               "Each measure uses its own recorded dates." if separate else alignment,
               "Workouts and nutrition use daily totals. Other readings use daily averages. Missing data is excluded."]
    details.extend(table["warnings"])
    for i, (kind, *args) in enumerate(steps):
        if kind == "FORMULA":
            expr = ask_formula.Formula(args[0], ask_formula.schema(steps[:i]))
            result_unit = "%" if args[1] else expr.unit
            names_by_field[RESULT] = expr.title()
            formats.pop(RESULT, None)
            details.append("Daily formula · " + expr.source)
            if rows:
                details.extend(expr.trace())
            if RESULT not in display:
                display.append(RESULT)
        elif kind == "CALC":
            method, x, y = args
            symbol = "+" if method == "ADD" else "−"
            formula = f"{label(x)} {symbol} {label(y)}"
            names_by_field[RESULT] = f"Absolute difference ({formula})" if method == "GAP" else formula
            formats[RESULT] = x
            details.append(names_by_field[RESULT])
            if RESULT not in display:
                display.append(RESULT)
        elif kind == "FILTER":
            f, test, value = args
            details.append(names_by_field[f] + " " + PREDICATES[test][0] + " " + fmt(f, [value]))
        elif kind in RANK:
            details.append(("Highest " if kind == "MAX" else "Lowest ") + names_by_field[args[0]] + " (including ties)")
        elif kind == "EXCLUDE":
            details.append("Excluded the selected dates from the preceding comparison.")
    header = " · ".join(names_by_field[f] for f in display)

    def show(day, row):
        stamp = day
        if plan.get("next"):
            stamp += " → " + (date.fromisoformat(day) + DAY).isoformat()
        return stamp + " · " + " · ".join(fmt(f, row[f]) for f in display)

    count = f"{len(rows)} matching " + ("date" if len(rows) == 1 else "dates")
    lines = []
    if op == "FORMULA":
        source, percent = plan["summary"]
        expr = ask_formula.Formula(source, ask_formula.schema(steps))
        value = expr.calculate(rows)
        details.append("Summary formula · " + source)
        if rows:
            details.extend(expr.trace())
        if value is None:
            lines.append("I found no matching dates for this calculation.")
        else:
            result = calculated([value], "%" if percent else expr.unit)
            lines.append(f"{result} across {count}.")
            lines.append("Calculation · " + expr.title())
    elif aggregate:
        groups = ["Weekdays", "Weekends"] if op == "GROUP" else [""]
        for group in groups:
            if group:
                lines.append(group)
            for f in output:
                values = columns[f] if separate else {d:r[f] for d,r in rows.items()}
                items = [v for d,v in values.items() if not group or
                         (date.fromisoformat(d).weekday() >= 5) == (group == "Weekends")]
                if before and steps[-1] == ["EXCLUDE"] and op in ("MEAN", "TOTAL"):
                    fn = mean if op == "MEAN" else sum
                    original = [fn(col) for col in zip(*(r[f] for r in before.values()))]
                    kind = "average" if op == "MEAN" else "total"
                    removed = sorted(before.keys() - rows.keys())
                    details.append("Excluded · " + ", ".join(removed))
                    if items:
                        current = [fn(col) for col in zip(*items)]
                        change = [x-y for x,y in zip(current, original)]
                        lines.append(f"{names_by_field[f]} {kind} changed by {fmt(f, change, True)}, "
                                     f"from {fmt(f, original)} to {fmt(f, current)} "
                                     f"after excluding {len(removed)} of {len(before)} dates.")
                    else:
                        lines.append("No matching dates remain after the exclusion.")
                    continue
                if op == "MEAN" and items and f != RESULT:
                    lines.append(data.average_summary(f, sorted(values.items()), daily=True))
                    continue
                fn = sum if op == "TOTAL" else mean
                kind = "Total" if op == "TOTAL" else "Daily average"
                result = fmt(f, [fn(col) for col in zip(*items)]) if items else "No readings"
                lines.append(f"{names_by_field[f]} · {kind} {result} ({len(items)} days)")
    elif op == "RELATE":
        x, y = fields
        pairs = [(r[x][0], r[y][0]) for r in rows.values()]
        days = [d + " → " + (date.fromisoformat(d) + DAY).isoformat() if plan.get("next") else d for d in rows]
        summary = data.describe_pairs(x, y, pairs, days, following=bool(plan.get("next")))
        lines.append(summary if count in summary else count + ". " + summary)
        lines.append(alignment)
    elif op == "COUNT" or not rows:
        lines.append(f"I found {count} for {names}.")
        if plan.get("next"):
            lines.append(alignment)
    else:
        if op in RANK:
            lines.append(("Highest " if op == "MAX" else "Lowest ") + names_by_field[plan["key"]].lower())
        lines.append(("Date → Wake date" if plan.get("next") else "Date") + " · " + header)
        lines.extend(show(d, rows[d]) for d in reversed(rows))
    if separate:
        for f in fields:
            details.append(label(f))
            details.extend(d + " · " + data.fmt(f,v) for d,v in sorted(columns[f].items(), reverse=True))
    else:
        details.append(count + " · " + header)
        details.extend(show(d, rows[d]) for d in reversed(rows))
    if any("STDEV(" in line for line in details):
        details.append("Standard deviation uses the population of selected dates.")
    memory = dict(plan=plan, table=table, selection=None if separate else list(rows))
    return dict(text="\n".join(lines), title="Sources · " + period, details="\n".join(details),
                context="Analysis " + op + " " + plan["period"] + " " + " ".join(fields),
                eligible=list(eligible), memory=[dict(analysis=memory)])
