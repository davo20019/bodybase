"""Where data lives, and which machines to watch."""
import tomllib
from dataclasses import dataclass, field
from pathlib import Path

KINDS = ("bike", "treadmill", "rower", "elliptical")
TEMPLATE = """\
# BodyReadout settings. Restart the tracker after editing.

# Used only to estimate treadmill calories. Remove the # and set yours.
# weight_lb = 170

# Joints to spare because of an injury: "elbow", "wrist", "shoulder", "knee", "back".
# The strength routine leaves out or swaps every exercise that loads them.
# avoid = ["elbow"]

# units = "km"       # the TV page shows miles unless you set this
# web_port = 8770    # where the TV page is served

# Where to keep daily copies of your workouts. The default is a folder on this
# computer, which won't help if its disk fails. Better: a folder on another drive,
# or one that syncs to the cloud.
# backup_folder = "~/Library/Mobile Documents/com~apple~CloudDocs/BodyReadout"

# Google TV to open the page on when you start moving. Pair it once first:
# bodyreadout pair-tv
# tv = "Living room TV"

# A watch or chest strap that broadcasts heart rate over Bluetooth. Its name is
# shown by: bodyreadout scan. It is used only while you're working out.
# heart_rate = "Galaxy Watch"

# One block per machine. `name` is its Bluetooth name (run: bodyreadout scan).
# [[machines]]
# kind = "bike"            # bike, treadmill, rower or elliptical
# name = "MY-BIKE"
# resistance_scale = 1.0   # multiply the raw value to match your display
"""


@dataclass(frozen=True)
class Machine:
    kind: str
    name: str
    resistance_scale: float = 1.0
    address: str | None = None  # selected peripheral, independent of its display name


@dataclass(frozen=True)
class Config:
    machines: list = field(default_factory=list)
    weight_kg: float | None = None
    units: str = "mi"
    web_port: int = 8770
    tv: str | None = None
    heart_rate: str | None = None
    avoid: tuple = ()
    backup_folder: Path | None = None  # None: next to the database


def data_dir():
    from pulse_insights.platform_io import data_path, private_dir
    return private_dir(data_path("tracker"))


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
    from .strength import JOINTS
    avoid = tuple(raw.get("avoid", ()))
    if unknown := set(avoid) - set(JOINTS):
        raise ValueError(f"config: avoid can only list {', '.join(JOINTS)}, not {', '.join(sorted(map(str, unknown)))}")
    lb = raw.get("weight_lb")
    units = raw.get("units", "mi")
    if units not in ("mi", "km"):
        raise ValueError(f"config: units must be mi or km, not {units!r}")
    return Config(machines, lb * 0.45359237 if lb else None, units, int(raw.get("web_port", 8770)),
                  raw.get("tv"), raw.get("heart_rate"), avoid,
                  Path(folder).expanduser() if (folder := raw.get("backup_folder")) else None)
