"""Read-only arithmetic on typed daily columns. Parse expressions, never execute model code."""
import ast
import math
import operator
import re
from statistics import mean, median, pstdev

from bodyreadout import ask_steps
from bodyreadout.ask_tools import FIELDS


BINARY = {ast.Add: operator.add, ast.Sub: operator.sub, ast.Mult: operator.mul, ast.Div: operator.truediv}
REDUCE = {"MEAN": mean, "MEDIAN": median, "SUM": math.fsum, "MIN": min,
          "MAX": max, "STDEV": pstdev, "COUNT": len}
ELEMENT = {"ABS": abs, "SQRT": math.sqrt}


class Undefined(ValueError):
    """The selected data do not support the formula."""


def units(fields):
    # The weight display preference is applied only when formatting the result.
    return {f:FIELDS[f][1] or "weight" for f in fields if FIELDS[f][2] != "cuff"}


def combine(op, left, right):
    if op in (ast.Add, ast.Sub):
        if left != right:
            raise ValueError("Only add or subtract matching units.")
        return left
    if op == ast.Div and left == right:
        return ""
    if not right:
        return left
    if op == ast.Mult and not left:
        return right
    if op == ast.Mult and left == right and not left.endswith("²"):
        return left + "²"
    raise ValueError("Use a unitless factor or divide quantities in the same unit.")


class Formula:
    """Infer scalar/column shape and units before accessing any records."""

    def __init__(self, source, columns):
        if (not isinstance(source, str) or len(source) > 256 or
                not re.fullmatch(r"[A-Za-z0-9_ +*/().-]+", source)):
            raise ValueError("Return a single arithmetic expression.")
        try:
            self.tree = ast.parse(source.strip().upper(), mode="eval").body
        except (SyntaxError, ValueError, RecursionError):
            raise ValueError("Check parentheses and operators.") from None
        if sum(1 for _ in ast.walk(self.tree)) > 96:
            raise ValueError("Simplify the expression.")
        self.columns = columns
        self.refs = set()
        self.numbers = set()
        self.literals = {}
        self.functions = set()
        self.types = {}
        self.unit, self.daily = self.read(self.tree)
        self.steps = ask_steps.compile_steps(self.tree, self.types)
        if not self.refs or isinstance(self.tree, ast.Name):
            raise ValueError("Calculate something using the available columns.")
        self.source = ast.unparse(self.tree)

    def read(self, node):
        self.types[node] = self.infer(node)
        return self.types[node]

    def infer(self, node):
        if isinstance(node, ast.Name) and node.id in self.columns:
            self.refs.add(node.id)
            return self.columns[node.id], True
        if (isinstance(node, ast.Constant) and type(node.value) in (int, float)
                and 0 <= node.value <= 1_000_000):
            self.numbers.add(node.value)
            self.literals[str(node.value)] = float(node.value)
            return "", False
        if isinstance(node, ast.UnaryOp) and isinstance(node.op, ast.USub):
            return self.read(node.operand)
        if isinstance(node, ast.BinOp) and type(node.op) in BINARY:
            left, x = self.read(node.left)
            right, y = self.read(node.right)
            return combine(type(node.op), left, right), x or y
        if (isinstance(node, ast.Call) and isinstance(node.func, ast.Name)
                and not node.keywords and len(node.args) == 1):
            name = node.func.id
            self.functions.add(name)
            unit, daily = self.read(node.args[0])
            if name in REDUCE and daily:
                return ("" if name == "COUNT" else unit), False
            if name == "ABS":
                return unit, daily
            if name == "SQRT" and (not unit or unit.endswith("²")):
                return unit.removesuffix("²"), daily
        raise ValueError("Use only listed columns, arithmetic and one-argument functions.")

    def calculate(self, rows):
        if not rows:
            return [] if self.daily else None
        values = {f:[float(row[f][0]) for row in rows.values()] for f in self.refs}
        values.update(self.literals)
        if any(not math.isfinite(x) for f in self.refs for x in values[f]):
            raise Undefined
        operators = {"+":operator.add, "−":operator.sub, "×":operator.mul, "÷":operator.truediv,
                     "NEG":operator.neg, **ELEMENT}
        try:
            for step in self.steps:
                args = [values[name] for name in step.inputs]
                op = step.operator
                if op in REDUCE:
                    if op == "STDEV" and len(rows) < 2:
                        raise Undefined
                    value = float(REDUCE[op](args[0]))
                elif step.daily:
                    fn = operators[op]
                    value = [fn(*(a[i] if isinstance(a,list) else a for a in args))
                             for i in range(len(rows))]
                else:
                    value = operators[op](*args)
                ask_steps.verify(step, args, value, len(rows))
                values[step.name] = value
        except ask_steps.VerificationError:
            raise
        except (ArithmeticError, ValueError):
            raise Undefined from None
        return value

    def trace(self):
        return [step.describe() for step in self.steps]

    def title(self):
        names = {f:FIELDS[f][0].removesuffix(" per meal").lower() for f in FIELDS}
        names["RESULT"] = "previous result"
        return re.sub(r"[A-Z_]+", lambda m:names.get(m[0], m[0].lower()), self.source).replace("*","×")


def prompt(columns, attempt, correction=""):
    # No candidate or record values are shown to the second translation.
    if set(columns) == {"RESULT"} and attempt != 1:
        intro = ("Use only RESULT, the column calculated previously." if not attempt else
                 "Write a formula using the single variable RESULT. Use uppercase function names.")
        return (intro + " Output a single expression. Use + - * / ABS MEAN MEDIAN SUM COUNT MIN MAX STDEV.\n")
    if attempt < 2:
        intro = ("Translate English to a math expression. Output one expression and nothing else. "
                 "Work out which operations apply to whole columns vs individual rows." if not attempt else
                 "Translate the request into an expression using the given variable names, one expression only. "
                 "Use RESULT for a previous calculation.")
        extra = ("Question: What is the mean of C multiplied by D\nExpression: MEAN(C * D)" if not attempt else
                 "Question: Find the median of those results\nExpression: MEDIAN(RESULT)")
        return intro + """ Use arithmetic + - * / and ABS(x), MEAN(x), MEDIAN(x), SUM(x), STDEV(x), SQRT(x), MIN(x), MAX(x).
Columns: A B
Question: What is the ratio of total A to total B
Expression: SUM(A) / SUM(B)
Question: For each row express B as a percentage of A
Expression: B / A * 100
Question: How far is each A from its typical median value
Expression: ABS(A - MEDIAN(A))
""" + extra + "\nColumns: " + " ".join(columns) + "\n"
    return (correction + "Write one math expression using the column codes. Return only the expression. "
            "Columns are daily vectors. Use + - * / and parentheses. ABS and SQRT operate per value. "
            "MEAN, MEDIAN, SUM, MIN, MAX, COUNT and STDEV (population) each take one column expression. "
            "For a ranking or a list, return the daily expression before ranking. "
            "For percentages multiply the ratio by 100. No invented constants. No assignments or prose.\n"
            "Columns: " + ", ".join(f + " (" + (u or "unitless") + ")" for f,u in columns.items()) + "\n")


def schema(steps):
    """Rebuild the types of saved columns on every turn, including after a restart."""
    columns = {}
    for kind, *args in steps:
        if kind == "JOIN":
            columns.update(units(args))
        elif kind == "CALC":
            columns["RESULT"] = columns[args[1]]
        elif kind == "FORMULA":
            source, percent = args
            formula = Formula(source, columns)
            if not formula.daily or type(percent) is not bool or percent and formula.unit:
                raise ValueError
            columns["RESULT"] = "%" if percent else formula.unit
    return columns


def requested(text):
    """Signals that a simpler operation would lose part of the question."""
    return bool(re.search(r"[%*/]|\b(?:formula|ratio|percent\w*|fraction|proportion|divid\w*|"
                          r"multipl\w*|median|spread|deviation|variation|variance|"
                          r"normalized?|squared|root|weighted|relative to)\b", text))


def proposal(raw, columns, request):
    """Check the generated math independently of the planner's field choices."""
    formula = Formula(raw.strip().strip("`").strip(), columns)
    text = request.text
    if not set(request.fields) <= formula.refs:
        raise ValueError("Use all requested measurements.")
    if re.search(r"\b(?:that|those|the|previous) (?:result|value|ratio|percentage)s?\b", text):
        if "RESULT" in columns and "RESULT" not in formula.refs:
            raise ValueError("Use RESULT for the previously calculated column.")
    if re.search(r"\b(?:under|over|above|below|at least|at most|than)\s*\d", text):
        raise ValueError("Apply a numeric filter in a separate step.")
    if re.search(r"\bmedian\b", text) and "MEDIAN" not in formula.functions:
        raise ValueError("Use MEDIAN as requested.")
    if re.search(r"\b(?:average|mean)\b", text) and "MEAN" not in formula.functions:
        raise ValueError("Use MEAN as requested.")
    if re.search(r"\b(?:standard deviation|coefficient of variation)\b", text) and "STDEV" not in formula.functions:
        raise ValueError("Use STDEV for population standard deviation.")
    if "/" not in formula.source and (re.search(r"\bdivid\w*\b", text) or (
            "RESULT" not in formula.refs and re.search(r"\b(?:ratio|fraction|proportion)\b", text))):
        raise ValueError("Include the requested division.")
    if re.search(r"\btotal[s]?\b", text) and "SUM" not in formula.functions and not formula.daily:
        raise ValueError("Use SUM for totals.")
    if re.search(r"\b(?:per|each|every) (?:matching )?(?:date|day|night)\b", text) and not formula.daily:
        raise ValueError("Return a value per date.")
    if re.search(r"\babsolute\b", text) and "ABS" not in formula.functions:
        raise ValueError("Use ABS for absolute values.")
    if (formula.daily and not request.rank and
            re.search(r"\b(?:what(?: is| was|['’]s) (?:the |my )?|calculate (?:the )?)(?:median|mean|average)\b", text)
            and not re.search(r"\b(?:each|every|daily|list)\b", text)):
        raise ValueError("Return a single summary of the daily values.")
    if request.rank and not formula.daily:
        raise ValueError("Return the expression for each date. Do not apply MAX or MIN.")
    percent = bool(re.search(r"%|\bpercent\w*\b", text)) and formula.unit != "%"
    if percent and not re.search(r"\b(?:change|less|more|difference|increase|decrease|lower|higher|minus)\b", text):
        if any(isinstance(n, ast.Sub) for n in ast.walk(formula.tree)):
            raise ValueError("A percentage and a percentage change are different quantities.")
    if percent and (formula.unit or 100 not in formula.numbers or "/" not in formula.source):
        raise ValueError("Express the requested percentage as a ratio multiplied by 100.")
    given = {float(v) for v in re.findall(r"\b\d+(?:\.\d+)?\b", text)}
    if not given <= formula.numbers or formula.numbers - given - ({100} if percent else set()) - {1,2}:
        raise ValueError("Use the supplied numbers exactly and no invented constants.")
    return formula, percent


def agrees(a, b):
    """Require equivalent shape, scale, inputs and behavior before reading any observations."""
    if (a.daily, a.unit, a.refs) != (b.daily, b.unit, b.refs):
        return False
    for n in (4, 7):
        # Distinct positive columns, varying order, ties and nonintegral values.
        rows = {i:{f:[1.25 + ((i+2*j+1)**2 % (n+3)) + j*.7] for j,f in enumerate(sorted(a.refs))}
                for i in range(n)}
        try:
            x, y = a.calculate(rows), b.calculate(rows)
        except Undefined:
            return False
        if not a.daily:
            x, y = [x], [y]
        if not all(math.isclose(l,r, rel_tol=1e-10, abs_tol=1e-12) for l,r in zip(x,y)):
            return False
    return True
