"""Read-only Bluetooth monitoring.

SAFETY: this module only subscribes to the data characteristics in SUBSCRIBE.
It never writes a characteristic, never pairs, and never touches a control
point. tests/test_safety.py enforces this. Keep it that way.
"""
import asyncio
import logging
import time

from bleak import BleakClient, BleakScanner

from . import fitshow, ftms, renpho
from .device_sdk.catalog import ROOT, WORKOUT, read

log = logging.getLogger(__name__)
BASE = "-0000-1000-8000-00805f9b34fb"
# Desktop subscriptions stay limited to the reviewed standard endpoints.
_PROFILES = {kind: read(ROOT / kind) for kind in WORKOUT}
FTMS = _PROFILES["bike"].service
HR_SERVICE = _PROFILES["heart_rate"].service
SUBSCRIBE = {kind: (d.characteristic, (d.extra,) if d.extra else ()) for kind, d in _PROFILES.items()}
ROWER_DATA = _PROFILES["rower"].characteristic
CROSS_TRAINER_DATA = _PROFILES["elliptical"].characteristic
BIKE_DATA = _PROFILES["bike"].characteristic
TREADMILL_DATA = _PROFILES["treadmill"].characteristic
FITSHOW_STATUS = _PROFILES["treadmill"].extra
HEART_RATE = _PROFILES["heart_rate"].characteristic
RENPHO_STATUS = _PROFILES["bike"].extra

DECODERS = {BIKE_DATA: ftms.decode_bike, TREADMILL_DATA: ftms.decode_treadmill,
            ROWER_DATA: ftms.decode_rower, CROSS_TRAINER_DATA: ftms.decode_elliptical}

STALE_AFTER = 15  # connected but silent for this long: reconnect
RETRY_DELAY = 5


def heart_rate(data):
    """Standard heart rate measurement. None if the sensor says it isn't touching skin."""
    b = bytes(data)
    if len(b) < 3 and (len(b) < 2 or b[0] & 1):
        raise ValueError(f"short heart rate packet: {b.hex()}")
    if b[0] & 0b100 and not b[0] & 0b10:
        return None
    return (int.from_bytes(b[1:3], "little") if b[0] & 1 else b[1]) or None


class Parser:
    """Turns raw notifications from one machine into readings."""

    def __init__(self, machine):
        self.machine = machine
        self.steps = None
        self.extra = {}
        self.fragments = {}
        self.fragment_at = 0

    def feed(self, uuid, data):
        if uuid == HEART_RATE:
            return {"heart_rate": heart_rate(data)}
        if uuid == FITSHOW_STATUS:
            self.steps = fitshow.steps(data)
            return None
        if uuid == RENPHO_STATUS:
            self.extra = renpho.decode(data) or self.extra
            return None
        try:
            v = DECODERS[uuid](data)
        except ValueError:
            self.fragments.clear()
            raise
        # FTMS More Data precedes the fragment containing the primary measurement.
        now = time.monotonic()
        if now - self.fragment_at > 2:
            self.fragments.clear()
        if v["flags"] & 1:
            self.fragment_at = now
            self.fragments.update(v)
            return None
        v, self.fragments = self.fragments | v, {}
        raw = v.get("resistance_raw")
        extra, self.extra = self.extra, {}  # use each one once, never a stale one
        return {
            "rate_per_min": v.get("rate_per_min"),
            "speed_kmh": v.get("speed_kmh"),
            "cadence_rpm": v.get("cadence_rpm"),
            "power_w": v.get("power_w"),
            "resistance": None if raw is None else raw * self.machine.resistance_scale,
            "incline_pct": v.get("incline_pct"),
            "heart_rate": v.get("heart_rate") or None,  # 0 means no reading
            "machine_distance_m": v.get("distance_m"),
            "machine_kcal": v.get("energy_kcal"),
            "steps": self.steps,
            **extra,
        }


class Monitor:
    """Keeps one machine connected and passes on its readings."""

    def __init__(self, machine, on_reading, is_paused):
        self.machine, self.on_reading, self.is_paused = machine, on_reading, is_paused
        self.status = "starting"
        self.fields = set()
        self.retired = False
        self.failing = False  # connected, but readings can't be saved

    def _set(self, status):
        if status != self.status:
            log.info("%s: %s", self.machine.name, status)
            self.status = status

    def _deliver(self, reading):
        if self.retired:
            return
        self.fields.update(k for k, v in reading.items() if v is not None and k != "vendor_raw")
        try:
            self.on_reading(self.machine, time.time(), reading)
        except Exception:
            if not self.failing:  # say it once, not every second
                log.exception("%s: could not save a reading", self.machine.name)
            self.failing = True
            self._set("connected, but NOT SAVING (see tracker.log)")
        else:
            if self.failing:
                self.failing = False
                self._set("connected")

    async def run(self):
        while True:
            try:
                if self.is_paused():
                    self._set("paused")
                    await asyncio.sleep(1)
                    continue
                await self._session()
            except asyncio.CancelledError:
                raise
            except Exception as e:
                self._set(f"error: {e or type(e).__name__}")
                await asyncio.sleep(RETRY_DELAY)

    async def _session(self):
        if self.status not in ("searching", "not found"):
            self._set("searching")
        device = await BleakScanner.find_device_by_filter(
            lambda d, adv: (d.address == self.machine.address if self.machine.address
                            else self.machine.name in (d.name, adv.local_name)), timeout=20)
        if device is None:
            self._set("not found")
            return
        if self.is_paused():
            return
        parser, last = Parser(self.machine), time.monotonic()

        def handler(uuid):
            def callback(_, data):
                nonlocal last
                try:
                    reading = parser.feed(uuid, data)
                except ValueError:
                    log.warning("%s: unsupported or incomplete workout notification", self.machine.name)
                    return
                if reading:
                    last = time.monotonic()
                    self._deliver(reading)
            return callback

        required, extras = SUBSCRIBE[self.machine.kind]
        async with BleakClient(device) as client:
            if client.services.get_characteristic(required) is None:
                raise RuntimeError(f"not a supported {self.machine.kind}")
            await client.start_notify(required, handler(required))
            for uuid in extras:
                try:
                    if client.services.get_characteristic(uuid) is not None:
                        await client.start_notify(uuid, handler(uuid))
                except Exception:
                    log.warning("Optional machine data unavailable")
            if not self.failing:
                self._set("connected")
            last = time.monotonic()
            while client.is_connected and not self.is_paused():
                if time.monotonic() - last > STALE_AFTER:
                    log.warning("%s: no data for %ss, reconnecting", self.machine.name, STALE_AFTER)
                    break
                await asyncio.sleep(0.5)
        self._set("disconnected")
        await asyncio.sleep(1)
