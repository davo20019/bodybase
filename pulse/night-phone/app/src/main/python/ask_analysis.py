"""Nano planner for the shared daily analysis engine."""
import re

from bodyreadout import ask_formula, ask_records, ask_steps
from bodyreadout.ask_table import MATH, PREDICATES, RANK, RESULT, label, program, wake
from bodyreadout.ask_tools import FIELDS
from bodyreadout.daily import OPS, analyze, window
from ask_plan import Request, number, review


# Nano makes one bounded choice at a time. Keep the snapshot out of every prompt.
OPERATIONS = """Classify the question about daily data. Return only the single best label.
COUNT = how many matching dates
LIST = show values for individual dates
MAX = highest, longest, most
MIN = lowest, shortest, least
TOTAL = sum for each measure
MEAN = average for each measure
RELATE = association between measures
KEEP = just change dates
GROUP = weekdays versus weekends
GAP = compute the absolute difference between two columns
SUBTRACT = subtract two columns in order
ADD = sum two columns on each date
EXCLUDE = remove previously ranked dates before recalculating
FORMULA = write a custom expression for any calculation the other actions cannot answer
OTHER = different request
"""
TRANSFORM = """What change should be made to the table before answering? Return one code.
GAP = calculate the absolute difference between columns
SUBTRACT = signed subtraction
ADD = calculate a sum
EXCLUDE = leave previously selected rows out
FILTER = limit rows by a numeric condition
JOIN = add or match measurements by date
NONE = none of the above
"""
REFERENCE = """Choose ONE label for the reference in the message.
BOTH = mentions both, each, these, those, that day, or the same period
NONE = no reference
"""
RANKING = """Classify the question about daily data. Return only one label.
MAX = which has the most, highest or longest
MIN = which has the least, lowest or shortest
OTHER = no ranking
"""


def catalog(fields):
    return "\n".join(f + " = " + label(f) for f in fields)


def codes(raw):
    names = raw.strip(" .*\n`").upper().replace(",", " ").split()
    if not set(names) < FIELDS.keys() or len(set(names)) != len(names):
        return []
    return names


def focus(question, phrase):
    # A lone adjective needs its surrounding noun or verb to identify a column.
    words = question.split()
    phrase = phrase.strip(' "*.')
    if not phrase or phrase.lower() not in question.lower():
        return question
    if len(phrase.split()) == 1:
        for i, word in enumerate(words):
            if word.lower().strip(".,?!") == phrase.lower():
                return " ".join(words[max(0,i-3):i+2])
    return phrase


def dispatch(question, previous, raw, state, unit, fallback):
    """Offer the analysis tool before dispatching an ordinary report or MCP read."""
    stage = state.get("analysis_step")
    prior = state.get("prior") or []
    memory = prior[0].get("analysis") if prior else None
    if not stage and (set(state) - {"prior","followup"} or raw.strip().startswith(("TOOL ", "ASK ", "ANSWER "))):
        # A daily table is not an MCP tool history.
        if memory:
            state.pop("prior")
        return fallback(question, previous, raw, state, unit)
    request = Request(question)
    period, time_only = request.period, request.time_only
    answer = raw.strip().strip("* .`").upper()
    plan = state.setdefault("analysis_plan", {})

    def ask(step, prompt, suffix="Label:", text=question, prefix="Question: "):
        state.update(analysis_step=step, review="analysis")
        return dict(prompt=prompt + prefix + text + "\n" + suffix, state=state)

    def ordinary():
        original = state.get("initial", raw)
        restored = {"prior":prior} if prior and not memory else {}
        return fallback(question, "" if memory else previous, original, restored, unit)

    def clarify(reason="Which measurements and units should I use?"):
        return dict(text="I couldn’t verify that comparison. " + reason,
                    title="Analysis", details="No calculation was returned.", memory=prior)

    def finish():
        old = memory["plan"] if state.get("reuse") else None
        try:
            if not time_only and plan["op"] in RANK and plan.get("steps", [None])[-1] != [plan["op"], plan["key"]]:
                plan["steps"].append([plan["op"], plan["key"]])
            request.check(plan, old, unit)
            window(plan)
        except (ValueError, TypeError, KeyError, IndexError, OverflowError):
            if request.exclude:
                return clarify("Which dates should I leave out of the original selection?")
            if request.math:
                return clarify("Which two measurements with the same units should I combine?")
            return clarify()
        if time_only:
            return run(old)
        if state.get("confirmed_formula"):
            return run(old)
        return ask("audit", review(plan, old))

    def run(old):
        try:
            result = analyze(plan, unit, memory if old and not period else None)
            if state.get("confirmed_formula"):
                result["details"] += "\nTwo independently generated formulas agreed before I read the records."
                if result["memory"][0]["analysis"]["selection"]:
                    result["details"] += " Each calculation step was checked on the selected dates."
            if state.get("expected_action"):
                result["details"] += "\nI rechecked the requested calculation before reading the records."
            elif state.get("retry_reason"):
                result["details"] += "\nI corrected the analysis plan before checking the records."
            return result
        except ask_steps.VerificationError:
            return clarify("An intermediate result failed its calculation check. No result was used.")
        except ask_formula.Undefined:
            return clarify("The formula is undefined for these dates. Check for zero divisors or too few readings.")
        except (ValueError, TypeError, KeyError, OverflowError, OSError):
            return clarify()

    def operation(reuse):
        state["reuse"] = reuse
        fields = plan.get("fields", [])
        if reuse:
            old = memory["plan"]
            steps = list(program(old))
            if not period and memory["table"]["unit"] != unit:
                return clarify("The weight unit has changed. Could you start a new comparison?")
            if "steps" not in old and memory.get("selection") is not None and not period:
                # Earlier builds only retained the final selection, so the
                # candidate set for exclusion cannot be reconstructed safely.
                if request.exclude or request.replace and request.numeric:
                    return clarify("Could you select the dates again before changing that filter?")
                steps.append(["KEEP", memory["selection"]])
            if request.replace and request.numeric and not request.formula:
                if sum(s[0] == "FILTER" for s in steps) != 1 or steps[-1][0] != "FILTER":
                    return clarify("Which filter should I replace?")
                steps.pop()
            extra = [f for f in fields if f not in old["fields"] and
                     (f in request.fields or request.extend)]
            if extra:
                steps.append(["JOIN", *extra])
            plan.update(fields=old["fields"] + extra, steps=steps, next=old.get("next", False),
                        matched=memory["selection"] is not None, period=period or old["period"])
        else:
            plan.update(period=period, steps=[["JOIN", *fields]], matched=request.reference)
        calculated = RESULT in ask_formula.schema(plan["steps"])
        extra = "RESULT = previous daily calculation\n" if calculated else ""
        return ask("operation", OPERATIONS + "Columns available:\n" + catalog(plan["fields"]) + "\n" + extra)

    def formula_columns():
        cols = ask_formula.schema(plan["steps"])
        if RESULT in cols and not request.fields and (state.get("followup") or request.reference or request.result):
            return {RESULT:cols[RESULT]}
        return cols

    def generate(reason=""):
        attempt = state.get("translations", 0)
        if attempt >= 4:
            return clarify("Could you specify which quantities to combine in the formula?")
        if attempt >= 2 or reason:
            state["retry_reason"] = "formula"
        cols = formula_columns()
        if not cols:
            return clarify()
        state["translations"] = attempt + 1
        if attempt == 3:
            return ask("expression", ask_steps.prompt(cols), "A =", prefix="Task: ")
        return ask("expression", ask_formula.prompt(cols, attempt, reason + " " if reason else ""), "Expression:")

    def alignment():
        fields = plan["fields"]
        if any(map(wake, fields)) and not all(map(wake, fields)):
            return ask("alignment", "Classify the time relationship in this question. Return one label only.\n"
                       "AFTER = explicitly requests a later wake date\n"
                       "SAME = no explicit sequence, or same date\n")
        return finish()

    def filters():
        if request.numeric:
            return ask("condition", ask_records.CONDITION, text=request.text)
        return alignment()

    def choose_fields(names):
        plan["fields"] = names
        if memory:
            if answer == "SAME" or set(names) == set(memory["plan"]["fields"]):
                return operation(True)
            return ask("reference", REFERENCE + "Previous columns:\n" +
                       catalog(memory["plan"]["fields"]) + "\n", prefix="Message: ")
        if request.reference and not period and len(names) < 2 and not request.formula:
            return clarify("Which dates or readings should I use for this follow-up?")
        if request.formula and not names:
            return clarify("Which measurements should I use in the formula?")
        if len(names) >= 2 or (names and (request.numeric or request.formula)):
            return operation(False)
        return ordinary()

    if not stage:
        if time_only or re.search(r"\b(diagnos\w*|prescri\w*|medication|dosage)\b", question.lower()):
            if time_only and memory:
                plan.update(memory["plan"], period=period)
                state["reuse"] = True
                return finish()
            return ordinary()
        state["initial"] = raw
        # A computed column belongs to the current selection. It has no source
        # code in the global catalog, so an unrelated reader cannot resolve it.
        if not request.fields and (request.result or state.get("followup")):
            if memory and (state.get("followup") or RESULT in ask_formula.schema(program(memory["plan"]))):
                return operation(True)
            if not prior and (request.reference or request.rank):
                return clarify("Which calculation should I use as the previous result?")
        return ask("fields", "Identify all measurements needed to answer the question. Return just their "
                   "codes separated by spaces. Use SAME if referring to previous measurements.\n"
                   + catalog(FIELDS) + "\n", "Codes:")
    if stage == "expression":
        try:
            columns = formula_columns()
            source = ask_steps.expand(raw, columns, question)
            complete = ask_steps.complete(source, columns, request.text, ask_formula.REDUCE)
            expr, percent = ask_formula.proposal(complete, columns, request)
            repaired = source != complete
            if repaired or source != raw.strip():
                state["retry_reason"] = "formula step"
            if not state["reuse"] and set(plan["fields"]) != expr.refs:
                raise ValueError("Use all selected columns.")
        except ValueError as error:
            return generate(str(error))
        candidates = state.setdefault("candidates", [])
        if not any(p == percent and not (repaired and partial) and
                   ask_formula.agrees(expr, ask_formula.Formula(candidate, columns))
                   for candidate,p,partial in candidates):
            candidates.append([expr.source, percent, repaired])
            return generate()
        state["confirmed_formula"] = True
        plan.update(period=plan.get("period") or "14", matched=True, output=[RESULT] if expr.daily else plan["fields"])
        if expr.daily:
            plan["steps"] = [*plan["steps"], ["FORMULA",expr.source,percent]]
            plan["op"] = request.rank or "LIST"
            if request.rank:
                plan["key"] = RESULT
        else:
            plan.update(op="FORMULA", summary=[expr.source,percent])
        return alignment()
    if stage == "check_action":
        # The independent extraction must corroborate both the original
        # wording and the compiled transformation. A second veto stops here.
        if answer != state["expected_action"]:
            return clarify("Which operation should I apply to these dates?")
        return run(memory["plan"] if state.get("reuse") else None)
    if stage == "audit":
        old = memory["plan"] if state.get("reuse") else None
        if answer == "OK":
            return run(old)
        if answer == "ACTION" and request.operation == plan["op"]:
            expected = request.math or ("EXCLUDE" if request.exclude else
                       "FILTER" if request.numeric else "JOIN" if plan["op"] == "LIST" else None)
            if expected:
                state.update(expected_action=expected, retry_reason="verify transformation")
                return ask("check_action", TRANSFORM, "Code:")
        if state.get("reviewed"):
            return clarify("Could you specify the columns and calculation to use?")
        # Re-plan without exposing any values or carrying over rejected choices.
        reason = {"FIELDS":"Check for missing or extra measurements.",
                  "ACTION":"Reconsider the calculation and any filters.",
                  "SCOPE":"Check the time period and previous selection."}.get(answer,
                         "Return only codes from the catalog.")
        state.update(reviewed=True, retry_reason=reason)
        plan.clear()
        state.pop("transform", None)
        state.pop("condition", None)
        return ask("fields", reason + " Identify every required measurement. Use SAME for the previous table. "
                   "Return only codes separated by spaces.\n" + catalog(FIELDS) + "\n", "Codes:")
    if stage == "fields":
        names = codes(raw)
        # Verify against the full vocabulary. A second look restricted to the
        # proposed columns cannot find a missing column.
        missing = set(request.fields) - set(names)
        if memory and answer == "SAME":
            missing -= set(memory["plan"]["fields"])
        if len(names) > 2 or (missing and (len(request.fields) >= 2 or memory or request.numeric)):
            plan["fields"] = names
            if missing:
                state["retry_reason"] = "missing columns"
            return ask("confirm", "Extract every measurement explicitly requested, including any "
                       "used for filtering. Return codes separated by spaces, or NONE if unrelated.\n"
                       + catalog(FIELDS) + "\n", "Codes:")
        return choose_fields(names)
    if stage == "confirm":
        original, revised = plan["fields"], codes(raw)
        required = set(request.fields)
        if required and required == set(revised):
            return choose_fields(revised)
        if required and required == set(original):
            return choose_fields(original)
        if required and set(original + revised) <= required:
            return choose_fields(request.fields)
        if set(original) == set(revised) and required <= set(original):
            return choose_fields(original)
        return clarify("Which measurements should be included together?")
    if stage == "reference":
        reuse = (state.get("followup") or request.reference or request.extend or request.exclude or request.math or (request.formula and not request.fields) or
                 answer.removeprefix("LABEL: ").strip("* ") == "BOTH")
        if reuse:
            return operation(True)
        return operation(False) if len(plan["fields"]) >= 2 else ordinary()
    if stage == "operation":
        refer_result = (state["reuse"] and not request.fields and not request.exclude and
                        RESULT in ask_formula.schema(plan["steps"]) and request.result)
        if refer_result and request.rank:
            plan.update(op=request.rank, key=RESULT)
            return alignment()
        if request.formula or answer == "FORMULA" or (refer_result and request.operation == "MEAN"):
            return generate()
        if state["reuse"] and request.numeric and answer in ("KEEP", "OTHER"):
            answer = "LIST" if request.replace else memory["plan"]["op"]
        if answer == "KEEP" and state["reuse"] and period and not request.operation and not request.numeric:
            plan.update(memory["plan"], period=period)
            return finish()
        transform = answer in MATH and not request.extend or answer == "EXCLUDE" and not request.operation
        if request.math or request.exclude or transform:
            method = request.math or ("EXCLUDE" if request.exclude else answer)
            if method == "EXCLUDE":
                plan["steps"].append(["EXCLUDE"])
            else:
                try:
                    plan["steps"].append(request.arithmetic(plan["fields"], method))
                except ValueError:
                    return clarify("Which two measurements should I combine?")
            state["transform"] = method
            return ask("reduce", "Identify the final result requested. If more than one operation is needed "
                       "pick the last one. Output one label only.\nLIST = return rows or add columns to the table\n"
                       "MAX = find the biggest or highest\nMIN = find the smallest or lowest\n"
                       "MEAN = calculate an average or a change in an average\nCOUNT = how many dates\n"
                       "TOTAL = calculate a sum\nRELATE = evaluate an association\nGROUP = compare groups\n")
        if answer == "OTHER" and (not request.operation or request.rank):
            return ask("rank", RANKING)
    if stage in ("rank", "operation", "reduce"):
        if request.operation and request.operation != answer:
            state["retry_reason"] = "operation"
            answer = request.operation
        if answer not in OPS:
            if state.get("transform"):
                return clarify("Should I list the calculated values or summarize them?")
            elif state.get("reuse") or request.numeric:
                return clarify("What should I calculate for those dates?")
            else:
                return ordinary()
        plan.update(op=answer, period=plan["period"] or ("30" if answer == "RELATE" else "14"))
        if answer == "RELATE":
            plan["fields"] = sorted(plan["fields"], key=lambda f: (wake(f), f != "BEDTIME"))
        if answer in ("MEAN", "TOTAL", "GROUP"):
            if state.get("transform") in MATH:
                plan["output"] = [RESULT]
            elif state["reuse"] and request.fields:
                plan["output"] = request.fields
        if answer in RANK:
            if state.get("transform") in MATH:
                plan["key"] = RESULT
                return filters()
            return ask("phrase", "Copy just the phrase describing the maximum or minimum from this question. "
                       "No explanation.\n", "Phrase:")
        return filters()
    if stage == "phrase":
        return ask("key", "Which value is being ranked? Return only its code.\n" +
                   catalog(plan["fields"]) + "\n", "Code:", focus(question, raw))
    if stage == "key":
        if request.rank_key and request.rank_key != answer:
            state["retry_reason"] = "rank column"
            answer = request.rank_key
        if answer not in plan["fields"]:
            return clarify()
        plan["key"] = answer
        return filters()
    if stage == "condition":
        try:
            test, value, given, field = number(request.text)
        except ValueError:
            return clarify("Which single threshold and unit should I use?")
        if (test or answer) not in PREDICATES:
            return clarify()
        state["condition"] = [test or answer, value, given, field]
        return ask("column", "Which measurement is constrained by a number? Return only its code.\n"
                   + catalog(plan["fields"]) + "\n", "Code:", request.text)
    if stage == "column":
        test, value, given, field = state["condition"]
        key = field or answer
        if key not in plan["fields"] or given and given != (FIELDS[key][1] or unit):
            return clarify()
        plan["steps"].append(["FILTER", key, test, value])
        return alignment()
    if stage == "alignment":
        if request.after or request.same:
            plan["next"] = request.after
        elif not state["reuse"]:
            plan["next"] = answer == "AFTER" and bool(re.search(r"\b(?:after|later|next|following)\b",
                                                                request.text)) and not request.reference
        return finish()
    return clarify()
