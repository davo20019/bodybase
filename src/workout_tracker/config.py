"""Where data lives, and which machines to watch."""
import os
import sys
import tomllib
from dataclasses import dataclass, field
from pathlib import Path

KINDS = ("bike", "treadmill")
TEMPLATE = """\
# Workout Tracker settings. Restart the tracker after editing.

# Used only to estimate treadmill calories. Remove the # and set yours.
# weight_lb = 170

# One block per machine. `name` is its Bluetooth name (run: workout-tracker scan).
# [[machines]]
# kind = "bike"            # bike or treadmill
# name = "MY-BIKE"
# resistance_scale = 1.0   # multiply the raw value to match your display
"""


@dataclass(frozen=True)
class Machine:
    kind: str
    name: str
    resistance_scale: float = 1.0


@dataclass(frozen=True)
class Config:
    machines: list = field(default_factory=list)
    weight_kg: float | None = None


def data_dir():
    if custom := os.environ.get("WORKOUT_TRACKER_HOME"):
        path = Path(custom)
    elif sys.platform == "darwin":
        path = Path.home() / "Library/Application Support/Workout Tracker"
    else:
        path = Path.home() / ".local/share/workout-tracker"
    path.mkdir(parents=True, exist_ok=True)
    return path


def load(path=None):
    path = path or data_dir() / "config.toml"
    if not path.exists():
        path.write_text(TEMPLATE, encoding="utf-8")
    raw = tomllib.loads(path.read_text(encoding="utf-8"))
    machines = [Machine(m["kind"], m["name"], float(m.get("resistance_scale", 1.0)))
                for m in raw.get("machines", [])]
    for m in machines:
        if m.kind not in KINDS:
            raise ValueError(f"config: unknown machine kind {m.kind!r}, use one of {KINDS}")
    if len({m.name for m in machines}) != len(machines):
        raise ValueError("config: two machines have the same name")
    lb = raw.get("weight_lb")
    return Config(machines, lb * 0.45359237 if lb else None)
