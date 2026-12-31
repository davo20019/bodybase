"""Typed, dependency-ordered arithmetic steps. Only local numeric inputs cross this boundary."""
import ast
from dataclasses import dataclass
import math
import re


class VerificationError(ValueError):
    pass


@dataclass(frozen=True)
class Step:
    name: str
    operator: str
    inputs: tuple
    daily: bool
    unit: str

    def describe(self):
        if len(self.inputs) == 2:
            body = f" {self.operator} ".join(self.inputs)
        else:
            body = f"{self.operator}({self.inputs[0]})"
        return f"{self.name} = {body}"


def compile_steps(tree, types):
    """Name common subexpressions once. An intermediate is either per-date or scalar."""
    steps = []
    symbols = {ast.Add:"+", ast.Sub:"−", ast.Mult:"×", ast.Div:"÷"}
    names = {}

    def visit(node):
        if isinstance(node, ast.Name):
            return node.id
        if isinstance(node, ast.Constant):
            return str(node.value)
        if isinstance(node, ast.BinOp):
            op, args = symbols[type(node.op)], (visit(node.left), visit(node.right))
        elif isinstance(node, ast.UnaryOp):
            op, args = "NEG", (visit(node.operand),)
        else:
            op, args = node.func.id, (visit(node.args[0]),)
        key = op, args
        if key not in names:
            unit, daily = types[node]
            names[key] = "S" + str(len(steps)+1)
            steps.append(Step(names[key], op, args, daily, unit))
        return names[key]

    visit(tree)
    return steps


def verify(step, args, result, size):
    """Cross-check each intermediate before a later operation can consume it."""
    def close(actual, expected):
        if not (math.isfinite(actual) and math.isfinite(expected) and
                math.isclose(actual, expected, rel_tol=1e-10, abs_tol=1e-12)):
            raise VerificationError(step.name)

    if isinstance(result, list) != step.daily or step.daily and len(result) != size:
        raise VerificationError(step.name)
    op = step.operator
    if op in {"COUNT", "SUM", "MEAN", "STDEV", "MIN", "MAX", "MEDIAN"}:
        values, = args
        if not isinstance(values,list) or len(values) != size:
            raise VerificationError(step.name)
        if op == "COUNT":
            expected = size
        elif op == "SUM":
            expected = math.fsum(reversed(values))
        elif op == "MEAN":
            expected = math.fsum(values)/size
        elif op == "STDEV":
            center = math.fsum(values)/size
            expected = math.sqrt(math.fsum((x-center)**2 for x in values)/size)
        else:
            ordered = sorted(values)
            if op == "MEDIAN":
                expected = (ordered[(size-1)//2]+ordered[size//2])/2
            else:
                expected = ordered[0] if op == "MIN" else ordered[-1]
        close(result, expected)
        return

    for i, value in enumerate(result if step.daily else [result]):
        x, *rest = (a[i] if isinstance(a,list) else a for a in args)
        if op == "ABS":
            close(value, x if x >= 0 else -x)
        elif op == "NEG":
            close(value, -x)
        elif op == "SQRT":
            if value < 0:
                raise VerificationError(step.name)
            close(value*value, x)
        elif op == "+":
            close(value, math.fsum((x,rest[0])))
        elif op == "−":
            close(value, math.fsum((x,-rest[0])))
        elif op == "×":
            close(value, rest[0]*x)
        elif op == "÷" and rest[0] != 0:
            close(value*rest[0], x)
        else:
            raise VerificationError(step.name)


def prompt(columns):
    return """Write a calculation program. Use + - * / and MEAN MEDIAN SUM ABS STDEV SQRT. Each line assigns one step. Return only equations.
Columns: X Y
Task: Subtract average X from Y
A = MEAN(X)
B = Y - A
Columns: X Y
Task: Divide X by Y
A = X / Y
Columns: """ + " ".join(columns) + "\n"


def expand(raw, columns, question):
    """Accept isolated equations or an echoed prompt. Never treat prose as code."""
    if len(raw) > 2048:
        raise ValueError("Return only the expression.")
    lines = [s.strip() for s in raw.strip().strip("`").splitlines() if s.strip()]
    if lines and lines[0].upper() == " ".join(columns):
        lines.pop(0)
    if lines and lines[0] == "Question: " + question:
        lines.pop(0)
    if not lines or len(lines)>16:
        raise ValueError("Simplify the calculation.")
    if len(lines)==1 and "=" not in lines[0]:
        return lines[0].removeprefix("Expression:").strip()

    # Expand earlier names into parenthesized subexpressions. Check the size on
    # every substitution and type-check the entire resulting tree afterwards.
    expressions = {}
    used = set()
    for i,line in enumerate(lines):
        match = re.fullmatch(r"([A-Z])\s*=\s*([A-Z0-9_ +*/().-]+)", line.upper())
        if not match or match[1] != chr(65+i) or match[1] in columns:
            raise ValueError("Use consecutive step names starting with A.")
        def replace(token):
            name = token[0]
            if name in columns or len(name)>1:
                return name
            if name not in expressions:
                raise ValueError("Use only previous steps.")
            used.add(name)
            return "(" + expressions[name] + ")"
        body = re.sub(r"[A-Z_]+", replace, match[2])
        if len(body)>256:
            raise ValueError("Simplify the expression.")
        expressions[match[1]] = body
    if len(used) != len(expressions)-1:
        raise ValueError("Use every step in the answer.")
    return body


def complete(source, columns, text, reductions):
    """Bind a named reduction with an omitted argument only for a unique input."""
    if len(columns) != 1:
        return source
    field, = columns
    aliases = {"average":"MEAN", "total":"SUM", "maximum":"MAX", "minimum":"MIN",
               **{name.lower():name for name in reductions}}
    requested = {aliases[w] for w in re.findall(r"[a-z]+", text.lower()) if w in aliases}
    def bind(token):
        name = aliases.get(token[0].lower())
        return f"{name}({field})" if name in requested else token[0]
    return re.sub(r"\b[A-Za-z]+\b(?!\s*\()", bind, source)
