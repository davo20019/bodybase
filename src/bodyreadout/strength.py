"""A guided dumbbell routine: what to do next, and a log of every set."""
import sqlite3
import time
from contextlib import closing
from dataclasses import dataclass

EFFORTS = ("easy", "ok", "hard", "skip")
IDLE = 45 * 60  # a forgotten session closes itself


@dataclass(frozen=True)
class Exercise:
    id: str
    name: str
    load: str
    start: int
    top: int        # once every set reaches this, it's time for something harder
    cue: str
    harder: str
    sets: int = 3
    unit: str = "reps"
    step: int = 1
    rest: int = 90
    each: str = ""
    strains: tuple = ()  # joints it puts real load on


JOINTS = ("elbow", "wrist", "shoulder", "knee", "back")

# One step of the routine per group. The first choice that spares every joint you avoid is used.
STEPS = ((
    Exercise("goblet_squat", "Goblet squat", "one 20 lb", 10, 15,
             "Hold it at your chest. Sit back and down, heels on the floor.", "Lower for 3 seconds each time",
             strains=("elbow", "wrist", "shoulder", "knee", "back")),
    Exercise("chair_squat", "Chair squat", "no weight", 10, 20,
             "Stand in front of a chair. Sit back until you touch it, then stand up.", "Lower for 3 seconds each time",
             strains=("knee",)),
), (
    Exercise("row", "One-arm row", "one 20 lb", 10, 15,
             "Hand on a bench or chair, back flat. Pull to your hip.", "Pause for 2 seconds at the top", each="each side",
             strains=("elbow", "wrist", "shoulder", "back")),
), (
    Exercise("floor_press", "Floor press", "a pair of 15 lb", 10, 15,
             "Lie on your back, knees bent. Elbows touch the floor gently.", "Use the pair of 20 lb",
             strains=("elbow", "wrist", "shoulder")),
    Exercise("split_squat", "Split squat", "no weight", 6, 12,
             "One foot forward, one back. Lower straight down. Stand near a wall for balance.",
             "Pause for 2 seconds at the bottom", each="each side", strains=("knee",)),
), (
    Exercise("deadlift", "Romanian deadlift", "a pair of 20 lb", 10, 15,
             "Push your hips back, back flat, weights close to your legs.", "Lower for 3 seconds each time",
             strains=("elbow", "wrist", "shoulder", "back")),
    Exercise("glute_bridge", "Glute bridge", "no weight", 10, 20,
             "Lie on your back, knees bent, arms relaxed. Lift your hips and squeeze.", "Pause for 3 seconds at the top"),
), (
    Exercise("press", "Overhead press", "a pair of 15 lb", 8, 12,
             "Squeeze your glutes. Press straight up without leaning back.", "Use the pair of 20 lb",
             strains=("elbow", "wrist", "shoulder", "back")),
    Exercise("calf_raise", "Calf raise", "no weight", 12, 20,
             "Stand near a wall. Rise onto your toes, then lower slowly.", "Pause for 2 seconds at the top"),
), (
    Exercise("plank", "Plank", "no weight", 20, 60,
             "Elbows under shoulders, body in one straight line. Keep breathing.", "Lift one foot at a time",
             unit="seconds", step=5, rest=60, strains=("elbow", "wrist", "shoulder", "back")),
    Exercise("dead_bug", "Dead bug", "no weight", 6, 12,
             "On your back, arms and knees up. Lower one leg and the opposite arm, back flat on the floor.",
             "Take 3 seconds to lower", each="each side", rest=60),
))
BY_ID = {e.id: e for step in STEPS for e in step}


def routine(avoid=()):
    fits = ([e for e in step if not set(e.strains) & set(avoid)] for step in STEPS)
    return tuple(f[0] for f in fits if f)


ROUTINE = routine()


def spare(avoid):
    """Use the routine for these settings from now on, in this process."""
    global ROUTINE
    ROUTINE = routine(avoid)


def target(db, e, before=None):
    """Last time's number, plus a little if every set was done and none felt hard."""
    last = db.execute("SELECT id FROM strength_sessions s WHERE ended_at IS NOT NULL AND id < ? AND EXISTS "
                      "(SELECT 1 FROM strength_sets WHERE session_id = s.id AND exercise = ? AND effort != 'skip') "
                      "ORDER BY id DESC LIMIT 1", (before or 1 << 60, e.id)).fetchone()
    if last is None:
        return e.start
    rows = db.execute("SELECT * FROM strength_sets WHERE session_id = ? AND exercise = ? AND effort != 'skip'",
                      (last["id"], e.id)).fetchall()
    goal = max(r["goal"] for r in rows)
    if any(r["effort"] == "hard" for r in rows) or len(rows) < e.sets or any(r["amount"] < r["goal"] for r in rows):
        return goal
    return min(goal + e.step, e.top)


def _active(db):
    return db.execute("SELECT * FROM strength_sessions WHERE ended_at IS NULL ORDER BY id DESC LIMIT 1").fetchone()


def _sets(db, session_id):
    return db.execute("SELECT * FROM strength_sets WHERE session_id = ? ORDER BY n", (session_id,)).fetchall()


def _plan(db, e, before=None):
    goal = target(db, e, before)
    return {"id": e.id, "name": e.name, "load": e.load, "sets": e.sets, "goal": goal, "unit": e.unit, "step": e.step,
            "each": e.each, "cue": e.cue, "harder": e.harder if goal >= e.top else None}


def state(db, now=None):
    now = now or time.time()
    s = _active(db)
    if s is None:
        last = db.execute("SELECT max(started_at) FROM strength_sessions WHERE ended_at IS NOT NULL").fetchone()[0]
        return {"active": False, "plan": [_plan(db, e) for e in ROUTINE], "last_at": last}
    sets = _sets(db, s["id"])
    done = len(sets)
    out = {"active": True, "started_at": s["started_at"], "elapsed_s": now - s["started_at"], "done": done,
           "total": sum(e.sets for e in ROUTINE), "exercise": None, "rest_left": 0}
    # Bind wearable and camera estimates to the exact session and set that requested them.
    out["set_key"] = f'{s["id"]}-{int(s["started_at"] * 1e6)}-{done}-{int(sets[-1]["done_at"] * 1e6) if sets else 0}'
    first = 0
    for number, e in enumerate(ROUTINE, 1):
        if done < first + e.sets:
            out |= {"exercise": _plan(db, e, s["id"]), "set": done - first + 1, "number": number, "of": len(ROUTINE)}
            if sets and sets[-1]["effort"] != "skip":
                rest = BY_ID[sets[-1]["exercise"]].rest
                out["rest_left"] = max(0, round(sets[-1]["done_at"] + rest - now))
            out["set_key"] += "-" + e.id
            break
        first += e.sets
    return out


def watch_request(path, request):
    """Paired watch can read the current prompt or confirm one active rep set."""
    with closing(open_db(path)) as db:
        if request != "current":
            db.execute("BEGIN IMMEDIATE")
        s = state(db)
        e = s.get("exercise")
        if not e or e["unit"] != "reps":
            return {"status": "inactive"}
        if request == "current":
            return dict(status="ready", key=s["set_key"], exercise=e["id"], name=e["name"],
                        each=e["each"], goal=e["goal"], number=s["set"], rest=s["rest_left"])
        fields = request.split()
        if len(fields) != 3 or fields[2] not in ("easy", "ok", "hard"):
            raise ValueError("Invalid set")
        key, reps, effort = fields
        if not reps.isdecimal() or not 1 <= int(reps) <= 600:
            raise ValueError("Invalid count")
        if key != s["set_key"]:
            return {"status": "changed"}
        log_set(db, s["done"], int(reps), effort)
        return {"status": "saved", "rest": BY_ID[e["id"]].rest}


def start(db, now=None):
    with db:
        db.execute("INSERT INTO strength_sessions (started_at) SELECT ? WHERE NOT EXISTS "
                   "(SELECT 1 FROM strength_sessions WHERE ended_at IS NULL)", (now or time.time(),))


def log_set(db, n, amount, effort, now=None):
    """n is how many sets the sender had seen, so a double tap counts once."""
    if effort not in EFFORTS or not 0 <= amount <= 600:
        raise ValueError("not a valid set")
    now = now or time.time()
    s, st = _active(db), state(db, now)
    if s is None or st["exercise"] is None or n != st["done"]:
        return
    e = st["exercise"]
    left = e["sets"] - st["set"] + 1 if effort == "skip" else 1  # skipping drops the rest of the exercise
    try:
        with db:
            db.executemany("INSERT INTO strength_sets (session_id, n, exercise, goal, amount, effort, done_at) "
                           "VALUES (?, ?, ?, ?, ?, ?, ?)",
                           [(s["id"], n + i, e["id"], e["goal"], 0 if effort == "skip" else amount, effort, now)
                            for i in range(left)])
    except sqlite3.IntegrityError:
        pass  # the other tap got there first


def undo(db):
    s = _active(db)
    if s:
        with db:
            db.execute("DELETE FROM strength_sets WHERE session_id = ? AND done_at = "
                       "(SELECT max(done_at) FROM strength_sets WHERE session_id = ?)", (s["id"], s["id"]))


def finish(db, now=None):
    s = _active(db)
    if s:
        real = [r for r in _sets(db, s["id"]) if r["effort"] != "skip"]
        with db:
            if real:
                db.execute("UPDATE strength_sessions SET ended_at = ? WHERE id = ?", (now or time.time(), s["id"]))
            else:
                db.execute("DELETE FROM strength_sessions WHERE id = ?", (s["id"],))


def active_id(path, now=None):
    """The current session's id, closing it first if it was forgotten."""
    now = now or time.time()
    with closing(open_db(path)) as db:
        s = _active(db)
        if s is None:
            return None
        sets = _sets(db, s["id"])
        last = sets[-1]["done_at"] if sets else s["started_at"]
        if now - last > IDLE:
            finish(db, last)
            return None
        return s["id"]


def history(db, window=None):
    # Fetch the selected sessions and their sets together, including sessions with only skipped sets.
    bounds = "AND s.started_at >= ? AND s.started_at < ?" if window else ""
    sessions = {}
    for row in db.execute("SELECT s.id,s.started_at,s.ended_at,t.exercise,t.amount,t.effort "
                          "FROM strength_sessions s LEFT JOIN strength_sets t ON t.session_id=s.id "
                          f"WHERE s.ended_at IS NOT NULL {bounds} ORDER BY s.id,t.n", window or ()):
        _, done = sessions.setdefault(row["id"], (row, {}))
        if row["effort"] is not None and row["effort"] != "skip":
            done.setdefault(row["exercise"], []).append(int(row["amount"]))
    out = []
    for s, done in sessions.values():
        out.append({"id": f"s{s['id']}", "kind": "strength", "started_at": s["started_at"],
                    "moving_s": s["ended_at"] - s["started_at"], "distance_m": 0,
                    "exercises": [{"name": BY_ID[k].name if k in BY_ID else k, "amounts": v,
                                   "unit": BY_ID[k].unit if k in BY_ID else "reps"} for k, v in done.items()]})
    return out


def open_db(path):
    db = sqlite3.connect(f"file:{path}?mode=rw", uri=True)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA foreign_keys=ON")
    return db
