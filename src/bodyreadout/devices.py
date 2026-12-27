"""Local fitness device registry. All operations run on the tracker's event loop."""
import asyncio
import hashlib
import json
import os
import secrets
import tempfile
import time
from dataclasses import dataclass, replace
from pathlib import Path

from . import ble
from .config import Machine

HEART = "heart_rate"
ACCESSORIES = ("cuff", "meter", "scale", "cpap")
FIELDS = {"speed_kmh": "Speed", "cadence_rpm": "Cadence", "power_w": "Power",
          "resistance": "Resistance", "incline_pct": "Incline", "heart_rate": "Heart rate",
          "machine_distance_m": "Distance", "machine_kcal": "Energy", "steps": "Steps"}


class DeviceError(Exception):
    """A message suitable for display on the local Devices page."""


@dataclass(frozen=True)
class Device:
    machine: Machine
    label: str
    enabled: bool = True

    @property
    def configured(self):
        return self.machine.address is None


def label(value):
    if not isinstance(value, str) or not 1 <= len(value.strip()) <= 64 or not value.isprintable():
        raise DeviceError("Use a name of 1 to 64 printable characters.")
    return value.strip()


def configured(settings):
    machines = list(settings.machines)
    if settings.heart_rate:
        machines.append(Machine(HEART, settings.heart_rate))
    for m in machines:
        key = hashlib.sha256(f"{m.kind}/{m.name}".encode()).hexdigest()
        yield key, Device(m, m.name)


def load(path, defaults):
    devices = defaults.copy()
    if not path.exists():
        return devices
    saved = json.loads(path.read_text(encoding="utf-8"))
    if saved["version"] != 1 or not isinstance(saved["devices"], dict):
        raise ValueError
    addresses = set()
    for key, item in saved["devices"].items():
        if not isinstance(item, dict) or type(item["enabled"]) is not bool:
            raise ValueError
        if "address" in item:
            address, kind = item["address"], item["kind"]
            if (len(key) != 32 or not isinstance(address, str) or not address
                    or address in addresses or kind not in ble.SUBSCRIBE):
                raise ValueError
            addresses.add(address)
            # The session key never changes on rename and never exposes a hardware address.
            machine = Machine(kind, "device-" + key, address=address)
        elif key in defaults:
            machine = defaults[key].machine
        else:
            continue  # removed from config.toml
        devices[key] = Device(machine, label(item["label"]), item["enabled"])
    # Explicit configuration takes priority if a sensor was added to the file later.
    have_heart = False
    for key, d in devices.items():
        if d.enabled and d.machine.kind == HEART:
            if have_heart:
                devices[key] = replace(d, enabled=False)
            have_heart = True
    return devices


def save(path, devices, defaults):
    entries = {}
    for key, d in devices.items():
        if defaults.get(key) == d:
            continue
        item = {"enabled": d.enabled, "label": d.label}
        if not d.configured:
            item.update(address=d.machine.address, kind=d.machine.kind)
        entries[key] = item
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False, mode="w", encoding="utf-8") as f:
        tmp = Path(f.name)
        try:
            json.dump({"version": 1, "devices": entries}, f)
            f.flush()
            os.fsync(f.fileno())
            f.close()
            os.replace(tmp, path)
        finally:
            tmp.unlink(missing_ok=True)


class Manager:
    def __init__(self, service):
        self.service = service
        self.path = service.db_path.parent / "devices.json"
        self.defaults = dict(configured(service.config))
        self.error = None
        self.lock = asyncio.Lock()
        self.accessories = {}
        self.phone_seen = 0
        self.setup = None
        self.nearby = {}
        try:
            self.devices = load(self.path, self.defaults)
        except (OSError, ValueError, KeyError, TypeError, DeviceError):
            self.devices = self.defaults.copy()
            self.error = "Could not load devices.json. Check the file and restart. Configuration tracking is still on."

    def state(self):
        rows = []
        for key, d in self.devices.items():
            m = self.service.tracking.get(key)
            status, fields = "disabled", []
            if m:
                status = m.status
                if self.service.is_paused():
                    status = "paused"
                elif d.machine.kind == HEART:
                    if self.service.on_wifi():
                        status = "using Wi-Fi"
                    elif self.service._resting():
                        status = "waiting for workout"
                fields = [v for k, v in FIELDS.items() if k in m.fields]
                if "rate_per_min" in m.fields:
                    fields.append("Stroke rate" if d.machine.kind == "rower" else "Step rate")
            session = self.service.sessions.get(d.machine.name) if d.machine.kind != HEART else None
            rows.append(dict(id=key, name=d.label, kind=d.machine.kind, configured=d.configured,
                             enabled=d.enabled, status=status, fields=fields, active=bool(session and session.active)))
        if self.setup and self.setup[1] < time.monotonic():
            self.setup = None
        return dict(devices=rows, paused=self.service.is_paused(), error=self.error,
                    phone=self.accessories, phone_recent=bool(self.phone_seen and time.monotonic()-self.phone_seen < 60),
                    setup=self.setup[0] if self.setup else None)

    def _known(self, device, adv):
        return any((m.address == device.address if m.address else m.name in (device.name, adv.local_name))
                   for m in (d.machine for d in self.devices.values()))

    async def _scan(self, expanded):
        self.nearby = {}
        found = await ble.BleakScanner.discover(timeout=8, return_adv=True)
        results = []
        for dev, adv in sorted(found.values(), key=lambda pair: -pair[1].rssi):
            services = {s.lower() for s in adv.service_uuids}
            category = ("Fitness machine" if ble.FTMS in services else
                        "Heart rate" if ble.HR_SERVICE in services else None)
            name = adv.local_name or dev.name
            if not category and not (expanded and name):
                continue
            key = secrets.token_hex(16)
            known = self._known(dev, adv)
            if not known:
                self.nearby[key] = (dev, adv, time.monotonic(), [])
            results.append(dict(id=key, name=name or category, category=category or "Unidentified",
                                suffix=dev.address[-4:], known=known))
        asyncio.get_running_loop().call_later(120, self.nearby.clear)
        return {"nearby": results}

    def _candidate(self, key):
        candidate = self.nearby.get(key)
        if not candidate or time.monotonic() - candidate[2] > 120 or self._known(*candidate[:2]):
            raise DeviceError("This device is already saved or the scan expired. Scan again.")
        return candidate

    async def _inspect(self, key):
        dev, _, _, kinds = self._candidate(key)
        kinds.clear()
        supported = []
        async with ble.BleakClient(dev) as client:
            for kind, (uuid, _) in ble.SUBSCRIBE.items():
                ch = client.services.get_characteristic(uuid)
                expected = ble.HR_SERVICE if kind == HEART else ble.FTMS
                if ch and ch.service_uuid.lower() == expected and "notify" in ch.properties:
                    supported.append(kind)
        kinds.extend(supported)
        if not kinds:
            raise DeviceError("No supported fitness data found. Check the machine’s Bluetooth sharing mode.")
        return {"kinds": kinds}

    def _change(self, action, body):
        key = body["id"]
        updated = self.devices.copy()
        if action == "connect":
            dev, _, _, kinds = self._candidate(key)
            kind = body["kind"]
            if kind not in kinds:
                raise DeviceError("Check this device’s supported data first.")
            key = secrets.token_hex(16)
            machine = Machine(kind, "device-" + key, address=dev.address)
            updated[key] = Device(machine, label(body["name"]))
        else:
            d = updated[key]
            if action == "rename":
                updated[key] = replace(d, label=label(body["name"]))
            elif action == "enable" and not d.enabled:
                updated[key] = replace(d, enabled=True)
            elif action == "forget":
                if d.configured:
                    updated[key] = replace(d, enabled=False)
                else:
                    del updated[key]
            else:
                raise DeviceError("Unknown device action.")
        if sum(d.enabled and d.machine.kind == HEART for d in updated.values()) > 1:
            raise DeviceError("A heart rate sensor is already set up. Remove or disable it first.")
        self.service.check_removal(updated)
        save(self.path, updated, self.defaults)
        self.devices = updated
        self.service.sync_devices()
        return self.state()

    async def request(self, action, body):
        if action == "state":
            return self.state()
        if action == "handoff":
            kind = body.get("kind")
            if kind not in (*ACCESSORIES, None):
                raise DeviceError("Unsupported phone device.")
            self.setup = (kind, time.monotonic()+300) if kind else None
            return self.state()
        if action == "phone":
            items = body.get("accessories")
            if not isinstance(items, dict) or any(k not in ACCESSORIES or v not in ("saved", "enabled", "paused")
                                                 for k, v in items.items()):
                raise DeviceError("Invalid phone inventory.")
            self.accessories, self.phone_seen = items.copy(), time.monotonic()
            if self.setup and self.setup[0] == body.get("accepted"):
                self.setup = None
            return self.state()
        if self.error:
            raise DeviceError(self.error)
        if self.lock.locked():
            raise DeviceError("Another device operation is in progress. Try again shortly.")
        async with self.lock:
            if action in ("scan", "inspect"):
                try:
                    async with asyncio.timeout(22):
                        if action == "scan":
                            return await self._scan(body.get("expanded") is True)
                        return await self._inspect(body["id"])
                except DeviceError:
                    raise
                except Exception:
                    raise DeviceError("Bluetooth unavailable or device busy. Check permissions, wake the device and retry.") from None
            try:
                return self._change(action, body)
            except OSError:
                raise DeviceError("Could not save device settings. Check the tracker folder.") from None
