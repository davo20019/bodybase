"""Capture three pulse windows around an exercise stop, never raw follow-up history."""
from collections import deque
from pulse_insights.workouts import pulse_drop


class Followup:
    def __init__(self):
        self.reset()

    def reset(self):
        self.session = None
        self.workout_id = self.end = None
        self.buffer = deque(maxlen=600)
        self.last = None

    def moving(self, session):
        if session is not self.session or session.id != self.workout_id:
            self.reset()
        self.session, self.workout_id, self.end = session, session.id, session.last_moving

    def pending(self, now):
        # Keep an existing pulse connection briefly, only if it gave pulse near the end.
        return (self.end is not None and 0 <= now-self.end <= 125
                and any(self.end-10 <= t <= self.end+2 for t, _ in self.buffer))

    def sample(self, t, bpm):
        if self.end is None or not bpm or not 20 <= bpm <= 250 or not self.end <= t <= self.end+125:
            return
        self.buffer.append((t, bpm))
        while self.buffer and self.buffer[0][0] < self.end-10:
            self.buffer.popleft()
        if self.session.active or t-self.end < 60:
            return
        self.flush(t)

    def flush(self, now):
        if self.end is None or now-self.end < 60 or self.session.active:
            return
        if now-self.end > 127:
            self.reset()
            return
        result = pulse_drop(self.buffer, self.end)
        if result == self.last or all(result[k] is None for k in ('drop_60s','drop_120s')):
            return
        # Only a persisted workout can receive results. Ignore discarded or reused IDs.
        db = self.session.store.db
        with db:
            db.execute("""INSERT OR REPLACE INTO recovery(workout_id,end_bpm,bpm_60s,bpm_120s)
                          SELECT id,?,?,? FROM workouts WHERE id=? AND ended_at=?""",
                       (result['end_bpm'],result['bpm_60s'],result['bpm_120s'],self.workout_id,self.end))
        self.last = result
