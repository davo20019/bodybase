"""Strict, data-only manifests shared by desktop, Android builds and simulation."""
from dataclasses import dataclass
import json
from pathlib import Path
import re
from uuid import UUID, uuid5, NAMESPACE_DNS

ROOT = Path(__file__).resolve().parent / "integrations"
MACHINES = ("bike", "treadmill", "rower", "elliptical")
WORKOUT = (*MACHINES, "heart_rate")
STREAMS = (*WORKOUT, "plx")
# The host owns measurement types, consent and readers. A manifest cannot grant access.
SIGNALS = {
    **dict.fromkeys(MACHINES, ("workout", "live_workout")),
    "heart_rate": ("workout", "live_workout", "cardiac"),
    "polar_h10": ("cardiac",),
    "qn_scale": ("weight",),
    "ua_651": ("pressure",),
    "glucose_meter": ("glucose",),
    "air11": (),
    "o2ring": ("live_oximetry", "oximetry", "oximetry_samples"),
    "plx": ("live_oximetry",),
}
EXTRAS = {"bike", "treadmill", "plx"}
ID = r"[a-z][a-z0-9_]{0,39}"


def check_id(key):
    if not isinstance(key, str) or not re.fullmatch(ID, key) or re.fullmatch(
            r"con|prn|aux|nul|com[1-9]|lpt[1-9]", key):
        raise ValueError("Use a lowercase device ID starting with a letter, up to 40 letters, digits or underscores")


def placeholder(key, role):
    return str(uuid5(NAMESPACE_DNS, f"{key}.{role}.invalid"))


def uuid(value):
    if isinstance(value, str):
        if re.fullmatch("[0-9a-fA-F]{4}", value):
            value = f"0000{value}-0000-1000-8000-00805f9b34fb"
        if len(value) == 36 and str(UUID(value)) == value.lower() and UUID(value).int:
            return value.lower()
    raise ValueError("Expected a 16-bit or canonical 128-bit Bluetooth UUID")


def _unique(pairs):
    if len(pairs) != len(dict(pairs)):
        raise ValueError("Duplicate JSON field")
    return dict(pairs)


@dataclass(frozen=True)
class Device:
    id: str
    name: str
    profile: str
    service: str
    characteristic: str
    extra: str | None = None
    prefixes: tuple = ()
    aliases: tuple = ()
    simulator_only: bool = False
    custom: bool = False

    @property
    def adapter(self):
        return "Adapter_" + self.id


def read(folder):
    check_id(folder.name)
    file = folder / "manifest.json"
    if folder.is_symlink() or file.is_symlink() or not file.is_file() or file.stat().st_size > 4096:
        raise ValueError("Expected a local manifest.json up to 4 KiB")
    data = json.loads(file.read_text(encoding="utf8"), object_pairs_hook=_unique)
    if not isinstance(data, dict) or type(data.get("version")) is not int or data.pop("version") != 1:
        raise ValueError("Expected manifest version 1")
    required = {"id", "name", "profile", "service", "characteristic"}
    if not required <= data.keys() or data.keys() - Device.__annotations__.keys():
        raise ValueError("Missing or unsupported manifest fields")
    key, profile = data["id"], data["profile"]
    if key != folder.name or profile not in STREAMS and profile != key:
        raise ValueError("Folder and ID must match. Choose a supported stream profile")
    if not isinstance(profile, str) or profile not in SIGNALS or key in SIGNALS and key != profile:
        raise ValueError("Unknown or reserved profile")
    if key not in SIGNALS and "simulator_only" not in data:
        raise ValueError("Set simulator_only explicitly for contributed integrations")
    for field in ("custom", "simulator_only"):
        if field in data and (type(data[field]) is not bool or key in SIGNALS):
            raise ValueError(f"Invalid {field} option")
    if ("extra" in data) != (key in EXTRAS):
        raise ValueError("Only built-in secondary endpoints are supported")
    if "prefixes" in data and key not in ("air11", "o2ring", "qn_scale"):
        raise ValueError("Use aliases for search. Stream matching requires both UUIDs")
    for field in ("prefixes", "aliases"):
        labels = data.get(field, [])
        if not isinstance(labels, list) or len(labels) > 16:
            raise ValueError(f"Expected a short list for {field}")
        data[field] = tuple(labels)
    for label in (data["name"], *data["aliases"], *data["prefixes"]):
        if not isinstance(label, str) or not re.fullmatch(r"[\w &+./()'-]{1,64}", label) or not label.strip():
            raise ValueError("Invalid device label")
    for field in ("service", "characteristic", "extra"):
        if field in data:
            data[field] = uuid(data[field])
    if not data.get("simulator_only") and any(
            data[field] == placeholder(key, role) for field, role in (("service", "service"), ("characteristic", "data"))):
        raise ValueError("Replace simulator UUIDs with documented endpoints before enabling")
    device = Device(**data)
    sources = {folder / f"{role}_{key}.java" for role in ("Adapter", "Example")} if device.custom else set()
    if set(folder.glob("*.java")) != sources or any(p.is_symlink() or not p.is_file() for p in sources):
        raise ValueError(f"Expected Adapter_{key}.java and Example_{key}.java only when custom is true")
    return device


def catalog(root=ROOT):
    devices, endpoints = {}, {}
    for folder in sorted(root.iterdir(), key=lambda p: (p.name not in SIGNALS, p.name)):
        if folder.name.startswith(".") or folder.name == "__pycache__" or not folder.is_dir():
            continue
        try:
            device = read(folder)
        except (ValueError, OSError) as error:
            raise ValueError(f"{folder.name} / {error}") from error
        devices[device.id] = device
        for char in filter(None, (device.characteristic, device.extra)):
            endpoint = (device.service, char)
            if endpoint in endpoints:
                raise ValueError(f"{device.id} duplicates {endpoints[endpoint]}. Reuse the existing integration")
            endpoints[endpoint] = device.id
    missing = SIGNALS.keys() - devices.keys()
    if missing:
        raise ValueError(f"Missing built-ins {sorted(missing)}")
    return devices
