"""Real roads and trails to follow. Progress carries over from one workout to the next."""
import json
import re
import time
from functools import cache
from importlib import resources


@cache
def load():
    files = (resources.files(__package__) / "routes").iterdir()
    return {r["id"]: r for r in sorted((json.loads(f.read_text(encoding="utf-8")) for f in files
                                        if re.fullmatch(r"[a-z-]+\.json", f.name)), key=lambda r: r["name"])}


def length(r):
    return (len(r["points"]) - 1) * r["step_m"]


def _total(db, kind, live_m):
    return db.execute("SELECT coalesce(sum(distance_m), 0) FROM workouts WHERE kind = ? AND ended_at IS NOT NULL",
                      (kind,)).fetchone()[0] + live_m


def choose(db, kind, route, live_m=0, now=None):
    """Start this route from the beginning. None goes back to the plain page."""
    if route is not None and (route not in load() or load()[route]["kind"] != kind):
        raise ValueError("no such route")
    with db:
        db.execute("DELETE FROM route_choice WHERE kind = ?", (kind,))
        if route:
            db.execute("INSERT INTO route_choice (kind, route, base_m, chosen_at) VALUES (?, ?, ?, ?)",
                       (kind, route, _total(db, kind, live_m), now or time.time()))


def current(db, kind, live_m=0):
    row = db.execute("SELECT * FROM route_choice WHERE kind = ?", (kind,)).fetchone()
    if row is None or row["route"] not in load():
        return None
    r = load()[row["route"]]
    total, gone = length(r), max(0, _total(db, kind, live_m) - row["base_m"])
    done = gone >= total
    at = gone % total if r["loop"] else min(gone, total)
    points, i = r["points"], int(at / r["step_m"])
    near = points[max(0, i - 1)], points[min(len(points) - 1, i + 2)]
    span = (min(len(points) - 1, i + 2) - max(0, i - 1)) * r["step_m"]
    return {"id": r["id"], "name": r["name"], "position_m": round(at, 1), "length_m": total, "finished": done,
            "elevation_m": points[i][2], "grade_pct": round((near[1][2] - near[0][2]) / span * 100, 1)}


def listing(db, live):
    return [{"id": r["id"], "name": r["name"], "kind": r["kind"], "length_m": length(r), "climb_m": r["climb_m"],
             "loop": r["loop"], "profile": [p[2] for p in r["points"][::max(1, len(r["points"]) // 120)]],
             "now": here if (here := current(db, r["kind"], live(r["kind"]))) and here["id"] == r["id"] else None}
            for r in load().values()]
