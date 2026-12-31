"""Post-calculation interpretation. Only scalar projections of the rows enter this stage.

Nano chooses an additional comparison, then writes a sentence. Recompute the
selected observation from the frozen rows on every pass. Model text is never
a tool request, a query, or a source of numbers.
"""
from datetime import date
import math
import re
from statistics import mean, median

from bodyreadout.ask_tools import Data, FIELDS


def field_name(field):
    if field == "SLEEP":
        return "sleep duration"
    if FIELDS[field][2] == "training":
        return FIELDS[field][0].lower().replace("duration", "time")
    return FIELDS[field][0].lower().removesuffix(" per meal")


def frame(columns, unit, *, scope="", rank=None, matched=False):
    # Retain the full numeric series, even when the Sources preview is truncated.
    series = {f:{day:v[0] for day,v in values.items() if len(v)==1}
              for f,values in columns.items() if FIELDS[f][2] != "cuff" and values}
    return dict(series=series, unit=unit, scope=scope, rank=rank, matched=matched)


def observations(basis):
    """Each entry combines a checkable claim and its supporting calculation."""
    data = Data(date.today(), date.today(), basis["unit"])
    series = basis["series"]
    options = {}

    def add(key, fact, proof):
        options[key] = fact, proof

    def show(field, value):
        if FIELDS[field][1]=="min" and value>=60 and round(value,1)==round(value):
            return data.daily_display(field, [value])
        return data.fmt(field, [value])

    def gap(field, a, b):
        if show(field,a) == show(field,b) or show(field,abs(a-b)) == show(field,0):
            return None
        up, down = ("longer","shorter") if FIELDS[field][1]=="min" else ("higher","lower")
        return show(field,abs(a-b)) + " " + (up if a>b else down)

    if basis["rank"]:
        op, field = basis["rank"]
        values = series.get(field, {})
        levels = sorted(set(values.values()),reverse=op=="MAX")
        if len(levels)>1 and (diff := gap(field,*levels[:2])):
            first, second = levels[:2]
            add("margin", f"The selected daily {field_name(field)} was {diff} than the next distinct value.",
                f"{show(field,first)} vs {show(field,second)} over {len(values)} eligible dates, keeping ties.")
        return options

    if basis.get("coverage"):
        counts = basis["coverage"]
        common = len(next(iter(series.values())))
        broadest = max(counts,key=counts.get)
        if counts[broadest] > common:
            add("coverage", f"Of {counts[broadest]} dates with {field_name(broadest)}, "
                f"{counts[broadest]-common} lacked at least one other requested measurement.",
                "Recorded dates · " + ", ".join(f"{field_name(f)} {n}" for f,n in counts.items())
                + f". Complete matches · {common}.")
            return options

    for f, values in series.items():
        name = field_name(f)
        n = len(values)
        if n < 2:
            continue
        nums = list(values.values())
        total = math.fsum(nums)
        group = FIELDS[f][2]
        if (group == "training" or f == "SCREEN") and total>0 and min(nums)>=0:
            peak = max(nums)
            share = round(100*peak/total)
            if nums.count(peak)==1 and 0<share<100:
                day = max(values, key=values.get)
                add("share."+f, f"Your busiest day accounted for {share}% of the total recorded {name}.",
                    f"{day} · {show(f,peak)} out of {show(f,total)} across {n} recorded dates.")
        if n < 3:
            continue
        mid = median(nums)
        avg = mean(nums)
        # Test how much the most atypical recorded date shifts the mean.
        extreme = max(values,key=lambda d:abs(values[d]-mid))
        value = values[extreme]
        without = mean(v for d,v in values.items() if d!=extreme)
        if nums.count(value)==1 and (diff := gap(f,without,avg)):
            edge = "highest" if value>mid else "lowest"
            moment = ("longest night" if value>mid else "shortest night") if f=="SLEEP" else f"{edge} daily {name}"
            add("influence."+f, f"Without your {moment}, the average would be {diff}.",
                f"{extreme} · {show(f,value)}. Mean across {n} dates · {show(f,avg)}. "
                f"Mean without that date · {show(f,without)}.")
        latest = max(values)
        earlier = [v for d,v in values.items() if d!=latest]
        if diff := gap(f,values[latest],median(earlier)):
            subject = "workout day" if f=="WORKOUT" else "recorded night" if f=="SLEEP" else name
            add("recent."+f, f"Your latest {subject} was {diff} than the median of the previous {n-1} recorded dates.",
                f"{latest} · {show(f,values[latest])} vs earlier median {show(f,median(earlier))}.")
        if group == "training" or f in ("SLEEP","BEDTIME","SCREEN","AWAKE"):
            below = sum(v<avg for v in nums)
            if 0<below<n and all(show(f,v)!=show(f,avg) for v in nums):
                add("below."+f, f"On {below} of {n} recorded dates, {name} was below your daily average.",
                    f"{name.capitalize()} · {below} daily values below {show(f,avg)} out of {n}.")
    if basis["matched"] and len(series)>=2:
        days = sorted(set.intersection(*(set(col) for col in series.values())))
        if len(days)>=3:
            # Use all adjacent recorded pairs, not just the most extreme two.
            first, *others = series
            for other in others:
                a,b = series[first],series[other]
                changes = [(a[d]-a[c])*(b[d]-b[c]) for c,d in zip(days,days[1:])]
                same = sum(z>0 for z in changes)
                opposite = sum(z<0 for z in changes)
                if not same and not opposite:
                    continue
                direction = "the same direction" if same>opposite else "opposite directions"
                add("changes."+first+"."+other,
                    f"{field_name(first).capitalize()} and {field_name(other)} moved in "
                    f"{direction} in {max(same,opposite)} of {len(changes)} comparisons between consecutive matched dates.",
                    f"{len(days)} matched dates · {same} changes together, {opposite} opposite, "
                    f"{len(changes)-same-opposite} with at least one unchanged value.")
    return options


def analysis_frame(memory, unit, eligible):
    plan = memory["plan"]
    fields = plan["fields"]
    columns = memory["table"]["columns"]
    if plan["op"] == "FORMULA":
        return frame({}, unit)
    selected = memory["selection"]
    if selected is None:
        return frame(columns, unit)
    from bodyreadout.ask_table import RESULT, execute, program
    rows, candidates, _ = execute(memory["table"], plan)
    fields = [f for f in plan.get("output", fields) if f != RESULT]
    rank = None
    if plan["op"] in ("MIN","MAX"):
        rank = [plan["op"],plan["key"]]
        if plan["key"] == RESULT:
            # The difference is a computed column, not a recorded measurement.
            return frame({}, unit)
        selected = eligible
        rows = candidates
    columns = {f:{d:rows[d][f] for d in selected} for f in fields}
    scope = "For these dates" if not rank else ""
    basis = frame(columns, unit, scope=scope, rank=rank, matched=True)
    if (plan["op"]=="COUNT" and len(program(plan)) == 1 and not plan.get("next")
            and selected and set(selected)==set(rows)):
        basis["coverage"] = {f:len(memory["table"]["columns"][f]) for f in basis["series"]}
    return basis


def calculation_frame(data, fields, op):
    columns = {f:dict(data.daily(f)) for f in fields}
    if op == "RELATE":
        x,y = fields
        from bodyreadout.ask_tools import DAY
        if data.next_night(x,y):
            columns[x] = {(date.fromisoformat(d)+DAY).isoformat():v for d,v in columns[x].items()}
        common = columns[x].keys() & columns[y].keys()
        columns = {f:{d:c[d] for d in common} for f,c in columns.items()}
        return frame(columns,data.unit,matched=True,scope="For these dates")
    return frame(columns,data.unit)


def prompt(stage, text, **state):
    return dict(prompt=text, state=dict(review=stage, **state))


def begin(question, result, unit):
    if "basis" in result:
        basis = result["basis"]
    else:
        history = result.get("memory") or []
        if not history or "analysis" not in history[0]:
            return {}
        basis = analysis_frame(history[0]["analysis"], unit, result.get("eligible",[]))
    choices = observations(basis)
    if not choices:
        return {}
    lines = ["F"+str(i)+" = "+fact for i,(fact,_) in enumerate(choices.values(),1)]
    # IDs resolve through this ordered list even if Android serializes a map in a different order.
    return prompt("reason", "Pick the single most useful fact to explain the answer to this question. "
                  "Prefer new context over repeating the answer. Output just the fact ID.\nQuestion: "
                  + question[:500] + "\nAnswer: " + result["text"][:550] + "\n" + "\n".join(lines) + "\nID:",
                  basis=basis, keys=list(choices))


def tokens(text):
    return re.findall(r"[+-]?\d+(?:\.\d+)?(?:\s*(?:%|min|bpm|ms|mg/dL|kg|lb|kcal|g))?", text)


def rejection(fact, draft):
    """Return a correction category, never the model's untrusted draft."""
    if (not draft or not draft.isprintable() or len(draft)>300 or not draft.endswith(".") or
            re.search(r"[{}\[\]`<>?!]|[.]\s|https?://",draft)):
        return "format"
    if tokens(draft)!=tokens(fact):
        return "figures"
    def anchors(s):
        return re.findall(r"\b(?:higher|lower|longer|shorter|below|above|median|opposite|same|highest|lowest|without|latest|previous|average|would|lacked|"
                          r"not|never|no|less|more|always|every|all|only|zero)\b",s.lower())
    if anchors(draft)!=anchors(fact):
        return "comparison"
    if re.search(r"\byou (?:had .* moved|noticed|observed)\b",draft,re.I):
        return "wording"
    # An explanation may change the connective prose, never introduce a new subject.
    def words(s):
        return {w.removesuffix("s") for w in re.findall(r"[a-z]+",s.lower())}
    glue = words("a an the this that was were had has have with at on it is in for of to than as by you your "
                 "from over out during across recorded time amount total accounted made up spent took day "
                 "reading value measured logged seen came measure data compared comparison about")
    if words(draft)-words(fact)-glue:
        return "scope"
    # Keep the subject and comparator on their original sides of the claim.
    def content(s):
        return [w.removesuffix("s") for w in re.findall(r"[a-z]+",s.lower())
                if w.removesuffix("s") not in glue]
    def normalize(s):
        # A scope phrase can be moved to the beginning of a sentence.
        s = re.sub(r"\bbetween consecutive matched dates\b","",s,flags=re.I)
        s = re.sub(r"\bin (\d+) (?:out )?of (\d+) comparisons\b","",s,flags=re.I)
        return s
    if "consecutive matched dates" in fact:
        if "consecutive matched dates" not in draft.lower():
            return "scope"
        fact, draft = normalize(fact), normalize(draft)
    if content(fact)!=content(draft):
        return "scope"
    return None


def consistent(fact, draft):
    return rejection(fact,draft) is None


CORRECTIONS = {
    "format": "Return just one short statement ending with a period. No question or formatting.",
    "figures": "Copy each number and its unit exactly, in order. No conversion or rounding.",
    "comparison": "Preserve the comparison words and their order, including direction and time.",
    "scope": "Keep each measurement and qualifier in place. Do not add claims or advice.",
    "wording": "Keep the original subject and verb. Avoid saying what the reader noticed.",
    "review": "Stay closer to the verified meaning. Use a complete, grammatical sentence.",
}


def retry(fact, state, reason):
    # A repeated failure would send Nano the same deterministic request again.
    # Carry only the correction categories, never a rejected draft or verdict.
    tried = state.get("corrections", [])
    if reason in tried:
        return None
    corrections = [*tried, reason]
    guidance = " ".join(CORRECTIONS[code] for code in corrections)
    return prompt("revise", guidance + " Edit this statement to sound natural and personal by using "
                  "'your' in place of 'the' where appropriate. Keep all content words, numbers, units, "
                  "and their order. Output only the edited statement.\nText: "+fact+"\nEdited:",
                  basis=state["basis"], key=state["key"], corrections=corrections)


def step(raw, state):
    basis = state["basis"]
    choices = observations(basis)
    stage = state["review"]
    if stage=="reason":
        match = re.fullmatch(r"F([1-9][0-9]{0,5})",raw.strip(" \n.*`").upper())
        if not match or int(match[1])>len(state["keys"]):
            return {}
        key = state["keys"][int(match[1])-1]
        if key not in choices:
            return {}
        fact = choices[key][0]
        return prompt("explain", "Rewrite the fact in one short conversational sentence. Address the reader as you. "
                      "Keep every number as digits and preserve all units. Keep the same measurements, direction "
                      "and comparison. No advice or speculation.\nFact: "+fact+"\nSentence:", basis=basis,key=key)
    if stage not in ("explain","revise","check") or state["key"] not in choices:
        return {}
    fact, proof = choices[state["key"]]
    corrections = state.get("corrections", [])
    draft = state["draft"] if stage=="check" else raw.strip().strip('"“”')
    failure = rejection(fact,draft)
    if stage=="check":
        if raw.strip().upper()!="YES":
            failure = failure or "review"
    elif not failure and draft!=fact:
        return prompt("check", "Is this a natural, grammatical sentence fully supported by the fact? Verify the measures, units, "
                      "denominator, comparison direction and time scope. Reject added claims. Respond only YES or NO."
                      "\nFact: "+fact+"\nSentence: "+draft+"\nAnswer:",basis=basis,key=state["key"],draft=draft,
                      corrections=corrections)
    if failure:
        repair = retry(fact,state,failure)
        if repair:
            return repair
    accepted = stage=="check" and not failure and draft!=fact
    text = draft if accepted else fact
    if basis["scope"] and state["key"].startswith(("share.","recent.")):
        text = basis["scope"]+", "+text[0].lower()+text[1:]
    mode = "Nano wording checked" if accepted else "Verified calculation"
    if corrections:
        mode += " · Revised and verified" if accepted else " · Original wording kept after retry"
    return dict(explanation=text, proof="Nano selected this comparison · "+mode+"\n"+proof)
