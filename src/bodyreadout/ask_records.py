"""Check numeric selections against complete, labelled rows from a read-only tool."""
from datetime import date, timedelta
import hashlib
import json
import math
import operator
import re

# The model selects a predicate and a column. It never supplies row identities,
# winning values, tie counts, or the list of matches.
CONDITION = """Choose the numeric condition on individual records. Return the single best label only.
MIN = smallest value including ties
MAX = largest value including ties
ZERO = none, never, no occurrences
EQUAL = a specific value
ABOVE = greater than
BELOW = less than
MISSING = field missing or unknown
OTHER = no numeric condition or unrelated
"""
PREDICATES = {"EQUAL": ("=", operator.eq), "ABOVE": (">", operator.gt), "BELOW": ("<", operator.lt)}
IDENTIFIER = re.compile(r"[a-zA-Z][a-zA-Z0-9_]*")
PARTIAL = " … [partial result]"


def numeric(value):
    return type(value) in (int, float) and math.isfinite(value)


def tables(value, path=()):
    """Discover record arrays without merging lists from different parent records."""
    if isinstance(value, dict):
        for key, part in value.items():
            if IDENTIFIER.fullmatch(key):
                yield from tables(part, path + (key,))
    elif isinstance(value, list) and value and all(isinstance(row, dict) for row in value):
        yield path, value


def signature(value):
    # Keep only a fingerprint across model calls when the preview omits rows.
    encoded = json.dumps(value, allow_nan=False, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(encoded.encode()).hexdigest()


def sequence(rows, key):
    """Recognize an index column by its values, independent of the reader schema."""
    return (rows[0].get(key) in (0, 1)
            and all(type(row.get(key)) is int and row[key] == rows[0][key] + i
                    for i, row in enumerate(rows)))


def describe(entry, value):
    columns = {}
    for path, rows in tables(value):
        fields = {key for row in rows for key, number in row.items()
                  if IDENTIFIER.fullmatch(key) and key != "id" and not key.endswith("_id") and numeric(number)}
        for key in sorted(fields):
            name = ".".join((*path, key)) if path else entry["name"] + "." + key
            columns[name] = [*path, key]
            if sequence(rows, key):
                entry.setdefault("indices", []).append(name)
    if columns:
        entry["columns"] = columns
        if entry["result"].endswith(PARTIAL):
            entry["snapshot"] = signature(value)


def choices(history):
    # A name must identify exactly one result. Qualify overlapping paths.
    out = {}
    for i, entry in enumerate(history):
        for column in entry.get("columns", {}):
            out.setdefault(column, []).append(i)
    return {name if len(indices) == 1 else f"r{i+1}.{name}": (i, name)
            for name, indices in out.items() for i in indices}


def words(text):
    return {w.removesuffix("s") for w in re.findall("[a-z]+", text.lower()) if len(w) > 2}


def candidates(question, history):
    fields = choices(history)
    indices = {key for key, (i, column) in fields.items() if column in history[i].get("indices", ())}
    tokens = words(question)
    named = {key for key in fields if tokens & words(key.rsplit(".", 1)[0])}
    fields = named or set(fields)
    explicit = {key for key in fields if tokens & words(key.split(".")[-1])}
    if explicit:
        return sorted(explicit - indices or explicit)
    prior = next((entry["selected"] for entry in reversed(history) if "selected" in entry), None)
    if prior in fields:
        return [prior]
    return sorted(fields)


def field_prompt(question, history):
    return ("Which numeric field is being compared or counted? Return just its name. If none apply return OTHER.\n"
            "Fields: " + ", ".join(candidates(question, history)) + "\nQuestion: " + question + "\nField:")


def field_choice(question, history, raw):
    available = candidates(question, history)
    field = raw.strip().strip("`").rstrip(".").lower()
    matches = [key for key in available if field in (key.lower(), key.split(".")[-1].lower())]
    return matches[0] if len(matches) == 1 else None


def condition(question, raw):
    op = raw.strip().upper().rstrip(".")
    if op in ("MIN", "MAX"):
        return op, None
    if op == "ZERO":
        return "EQUAL", 0
    if op in PREDICATES:
        # The model cannot invent a threshold. Ambiguous numbers need clarification.
        values = re.findall(r"(?<![\w.])[+-]?\d+(?:\.\d+)?(?!\w)", question)
        if len(values) == 1 and math.isfinite(float(values[0])):
            return op, float(values[0])
    return None


def records(entry, column, read):
    if "snapshot" in entry:
        name = entry["name"]
        call = entry["call"]
        if not call.startswith(name + "{"):
            raise ValueError
        value = read(name, json.loads(call[len(name):]))
        if signature(value) != entry["snapshot"]:
            raise ValueError("The record set changed")
    else:
        value = json.loads(entry["result"])
    *path, field = entry["columns"][column]
    for part in path:
        value = value[part]
    return value, field


def label_key(rows):
    # Prefer human-readable names and dates. Use row numbers to distinguish duplicates.
    keys = {key for row in rows for key in row if key not in ("id", "token") and not key.endswith("_id")}
    for key in sorted(keys, key=lambda k: (k not in ("name", "label", "title"), k)):
        if all(isinstance(r.get(key), str) and 0 < len(r[key]) <= 100 and r[key].isprintable() for r in rows):
            return key
    return next((key for key in sorted(keys) if sequence(rows, key)), None)


def labels(rows):
    key = label_key(rows)
    if key is None:
        return [f"Row {i+1}" for i in range(len(rows))]
    if type(rows[0][key]) is int:
        return [f"{key.capitalize()} {row[key]}" for row in rows]
    names = [row[key] for row in rows]
    if len(set(names)) != len(names):
        return [f"{name} (row {i+1})" for i, name in enumerate(names)]
    return names


def calendar_window(days):
    today = date.today()
    if 1 <= days <= today.toordinal():
        return [(today - timedelta(days=days-1)).isoformat(), today.isoformat()]


def select(history, field, operation, read):
    index, column = choices(history)[field]
    entry = history[index]
    rows, key = records(entry, column, read)
    in_scope = list(range(len(rows)))
    window = entry.get("window")
    dates = [k for k in rows[0] if window and all(isinstance(r.get(k), str) and
             re.match(r"^\d{4}-\d\d-\d\d(?:$|[T ])", r[k]) for r in rows)]
    if len(dates) == 1:
        in_scope = [i for i in in_scope if window[0] <= rows[i][dates[0]][:10] <= window[1]]
    measurements = [(i, rows[i][key]) for i in in_scope if numeric(rows[i].get(key))]
    if not measurements:
        raise ValueError
    op, threshold = operation
    table = column.rsplit(".", 1)[0].replace("_", " ").replace(".", " / ")
    measure = key.replace("_", " ")
    if op in ("MIN", "MAX"):
        threshold = (min if op == "MIN" else max)(v for _, v in measurements)
        test = operator.eq
        description = ("Minimum" if op == "MIN" else "Maximum") + f" {measure} · {threshold}"
    else:
        symbol, test = PREDICATES[op]
        description = f"{measure} {symbol} {threshold}"
    indices = [i for i, value in measurements if test(value, threshold)]
    names = labels(rows)
    # Materialize the answer from matching indices, including every tie. Keep
    # sorting, filtering and labelling on the same snapshot.
    count = len(indices)
    summary = f"{table.capitalize()} · {description}\n{count} of {len(measurements)} matched"
    if op in ("MIN", "MAX"):
        if count > 1:
            summary += " (tie)"
        elif len(measurements) == 1:
            summary += " · Only one value available for comparison."
    if indices:
        summary += "\n" + "\n".join(names[i] for i in indices[:8])
        if count > 8:
            summary += f"\nSee Sources for all {count} matches."
    excluded = len(in_scope) - len(measurements)
    if excluded:
        summary += f"\nExcluded {excluded} without a numeric value."
    proof = [f"Checked {len(rows)} individual records · {column}", description]
    if len(dates) == 1:
        proof.append(f"Included {len(in_scope)} records from {window[0]} to {window[1]}.")
    proof.extend(f"Row {i+1} · {names[i]} · {rows[i][key]}" for i in indices)
    for record in history:
        record.pop("selected", None)
    entry["selected"] = field
    return summary, "\n".join(proof)


def supported(text, history):
    """For free-form claims, a value attributed to a named row must occur there.

    Use only complete rows shown to the model. A hidden row must not rescue
    an unsupported attribution, even when its value occurs in another tool.
    """
    if not any(ch.isdigit() for ch in text):
        return True
    for entry in history:
        if "columns" not in entry:
            continue
        try:
            value = json.loads(entry["result"].removesuffix(PARTIAL))
        except ValueError:
            continue
        for _, rows in tables(value):
            key = label_key(rows)
            if key is None or not isinstance(rows[0][key], str):
                continue
            for sentence in re.split(r"[!?;\n]|\.(?=\s|$)", text):
                if not any(ch.isdigit() for ch in sentence):
                    continue
                named = [row for row in rows if row[key].casefold() in sentence.casefold()
                         and re.search(r"(?<!\w)" + re.escape(row[key]) + r"(?!\w)", sentence, re.I)]
                if not named:
                    continue
                # Multiple claims with ambiguous bindings should be split on retry.
                claim = sentence
                for row in named:
                    claim = re.sub(re.escape(row[key]), "", claim, flags=re.I)
                amounts = {float(n) for n in re.findall(r"(?<![\w.])[+-]?\d+(?:\.\d+)?(?!\w)", claim)}
                if len(named) > 1 and len(amounts) > 1:
                    return False
                for row in named:
                    fields = {k for k in row if numeric(row[k]) and k != "id" and not k.endswith("_id")}
                    explicit = {k for k in fields if k.replace("_", " ").lower() in sentence.lower()}
                    if not amounts <= {row[k] for k in (explicit or fields)}:
                        return False
    return True
