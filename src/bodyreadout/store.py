"""SQLite storage. Every reading is committed as it arrives, so a crash loses nothing."""
import sqlite3

SAMPLE = ("speed_kmh", "cadence_rpm", "power_w", "resistance", "incline_pct",
          "heart_rate", "machine_distance_m", "machine_kcal", "steps", "rate_per_min")
RAW = "vendor_raw"  # undecoded maker data, kept in case we learn to read more of it
PULSE_SOURCES = ("polar_h10", "bluetooth", "watch", "machine", "none")
SUMMARY = ("moving_s", "distance_m", "avg_speed_kmh", "max_speed_kmh", "avg_power_w", "max_power_w",
           "avg_cadence_rpm", "avg_incline_pct", "max_incline_pct", "avg_heart_rate", "max_heart_rate",
           "kcal_estimate", "machine_kcal", "machine_distance_m", "steps_unconfirmed", "avg_rate_per_min")


class Store:
    def __init__(self, path):
        self.db = sqlite3.connect(path)
        self.db.row_factory = sqlite3.Row
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("PRAGMA foreign_keys=ON")
        self.db.executescript(f"""
            CREATE TABLE IF NOT EXISTS workouts (
                id INTEGER PRIMARY KEY, machine TEXT NOT NULL, kind TEXT NOT NULL,
                started_at REAL NOT NULL, ended_at REAL,
                {", ".join(f"{c} REAL" for c in SUMMARY)});
            CREATE TABLE IF NOT EXISTS recovery (
                workout_id INTEGER PRIMARY KEY REFERENCES workouts(id) ON DELETE CASCADE,
                end_bpm REAL NOT NULL, bpm_60s REAL, bpm_120s REAL);
            CREATE TABLE IF NOT EXISTS workout_pulse_sources (
                workout_id INTEGER NOT NULL REFERENCES workouts(id) ON DELETE CASCADE,
                timestamp_ms INTEGER NOT NULL, source TEXT NOT NULL CHECK(source IN {PULSE_SOURCES}),
                PRIMARY KEY (workout_id, timestamp_ms)) WITHOUT ROWID;
            CREATE TABLE IF NOT EXISTS samples (
                workout_id INTEGER NOT NULL REFERENCES workouts(id) ON DELETE CASCADE,
                t REAL NOT NULL, {", ".join(f"{c} REAL" for c in SAMPLE)},
                {RAW} TEXT, PRIMARY KEY (workout_id, t)) WITHOUT ROWID;
            CREATE TABLE IF NOT EXISTS sleep (
                id TEXT PRIMARY KEY, started_at REAL NOT NULL, ended_at REAL NOT NULL, slept_s REAL NOT NULL,
                awake_s REAL, light_s REAL, deep_s REAL, rem_s REAL);
            CREATE TABLE IF NOT EXISTS health (
                kind TEXT NOT NULL, t REAL NOT NULL, value REAL NOT NULL, PRIMARY KEY (kind, t)) WITHOUT ROWID;
            CREATE TABLE IF NOT EXISTS route_choice (
                kind TEXT PRIMARY KEY, route TEXT NOT NULL, base_m REAL NOT NULL, chosen_at REAL NOT NULL);
            CREATE TABLE IF NOT EXISTS strength_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT, started_at REAL NOT NULL, ended_at REAL);
            CREATE TABLE IF NOT EXISTS strength_sets (
                session_id INTEGER NOT NULL REFERENCES strength_sessions(id) ON DELETE CASCADE,
                n INTEGER NOT NULL, exercise TEXT NOT NULL, goal REAL NOT NULL, amount REAL NOT NULL,
                effort TEXT NOT NULL, done_at REAL NOT NULL, PRIMARY KEY (session_id, n)) WITHOUT ROWID;
        """)
        if RAW not in {c["name"] for c in self.db.execute("PRAGMA table_info(samples)")}:
            self.db.execute(f"ALTER TABLE samples ADD COLUMN {RAW} TEXT")  # made by 0.1.0

        for table, column in (("samples", "rate_per_min"), ("workouts", "avg_rate_per_min")):
            if column not in {c["name"] for c in self.db.execute(f"PRAGMA table_info({table})")}:
                self.db.execute(f"ALTER TABLE {table} ADD COLUMN {column} REAL")

    def start(self, machine, t):
        with self.db:
            return self.db.execute("INSERT INTO workouts (machine, kind, started_at) VALUES (?, ?, ?)",
                                   (machine.name, machine.kind, t)).lastrowid

    def add(self, workout_id, t, reading):
        with self.db:
            self.db.execute(f"INSERT OR REPLACE INTO samples (workout_id, t, {', '.join((*SAMPLE, RAW))}) "
                            f"VALUES (?, ?{', ?' * (len(SAMPLE) + 1)})",
                            (workout_id, t, *(reading.get(c) for c in (*SAMPLE, RAW))))

    def samples(self, workout_id):
        return self.db.execute("SELECT * FROM samples WHERE workout_id = ? ORDER BY t", (workout_id,)).fetchall()

    def finish(self, workout_id, ended_at, summary):
        with self.db:
            self.db.execute(f"UPDATE workouts SET ended_at = ?, {', '.join(f'{c} = ?' for c in SUMMARY)} WHERE id = ?",
                            (ended_at, *(summary.get(c) for c in SUMMARY), workout_id))

    def discard(self, workout_id):
        with self.db:
            self.db.execute("DELETE FROM workouts WHERE id = ?", (workout_id,))

    def unfinished(self, machine):
        return self.db.execute("SELECT * FROM workouts WHERE ended_at IS NULL AND machine = ? ORDER BY id",
                               (machine.name,)).fetchall()
