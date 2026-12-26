"""Interactive Mac setup for Workout Tracker. Never stores test readings."""
import asyncio
import json
import os
from pathlib import Path
import tempfile
import tomllib

from workout_tracker import ble, config

HR_SERVICE = "0000180d-0000-1000-8000-00805f9b34fb"


def options(found):
    # Match the same two names Workout Tracker will look for at workout time.
    rows = []
    for dev, ad in found.values():
        if HR_SERVICE not in ad.service_uuids:
            continue
        name = ad.local_name or dev.name
        if name and name.isprintable() and name.strip():
            rows.append((dev, name))
    return rows


async def test_signal(dev, timeout=60):
    ready = asyncio.Event()
    count = 0

    def on_data(_, packet):
        nonlocal count
        try:
            bpm = ble.heart_rate(packet)
        except ValueError:
            return
        if bpm:
            count += 1
            if count >= 3:
                ready.set()

    async with ble.BleakClient(dev, timeout=15) as client:
        if client.services.get_characteristic(ble.HEART_RATE) is None:
            raise RuntimeError("This device has no standard heart rate measurement.")
        await client.start_notify(ble.HEART_RATE, on_data)
        await asyncio.wait_for(ready.wait(), timeout)


def updated(raw, name):
    old = tomllib.loads(raw.decode())
    if 'heart_rate' in old:
        raise ValueError("A heart rate setting already exists. No changes made.")
    new = ('heart_rate = ' + json.dumps(name, ensure_ascii=False) + '\n').encode() + raw
    if tomllib.loads(new.decode()) != dict(old, heart_rate=name):
        raise ValueError("Unable to preserve existing settings.")
    return new


def save(path, raw, name):
    new = updated(raw, name)
    if path.is_symlink() or path.read_bytes() != raw:
        raise ValueError("Config is a link or changed during setup. Stopping.")
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix='before-watch-', suffix='.toml',
                                     delete=False) as backup:
        backup.write(raw)
    with tempfile.TemporaryDirectory(dir=path.parent) as folder:
        temp = Path(folder) / 'config.toml'
        temp.write_bytes(new)
        temp.chmod(0o600)
        if config.load(temp).heart_rate != name or path.read_bytes() != raw:
            raise ValueError("Config check failed. Stopping.")
        os.replace(temp, path)
    return backup.name


async def main():
    path = config.data_dir() / "config.toml"
    raw = path.read_bytes()
    print("Galaxy Watch8   /   Workout Tracker\n")
    print("On your watch, open Workout Pulse and tap BLE (Start on unpaired installations).")
    print("Use a private space. Approve only your own connection. Bluetooth names are not proof of identity.")
    print("This test discards the readings. Your Mac may ask to let Terminal use Bluetooth.")
    input("Press Return when the watch is broadcasting, or Ctrl-C to cancel. ")
    print("Looking for heart rate sensors for 12 seconds…")
    found = await ble.BleakScanner.discover(timeout=12, return_adv=True, service_uuids=[HR_SERVICE])
    rows = options(found)
    if not rows:
        print("No named heart rate broadcast found. Check Bluetooth access, start the watch app,")
        print("disconnect other receivers and try again with the watch screen awake.")
        return
    for i, (_, name) in enumerate(rows, 1):
        print(f"  {i}. {name}")
    choice = input("Choose only your watch by number, or press Return to cancel. ").strip()
    if choice not in {str(i+1) for i in range(len(rows))}:
        return
    dev, name = rows[int(choice)-1]
    if sum(name in (d.name, adv.local_name) for d, adv in found.values()) != 1:
        print("More than one device matches that name. Stop the other broadcasts and retry.")
        return
    print("Tap Allow on the watch now. Waiting up to 60 seconds for three readings…")
    await test_signal(dev)
    print("Signal received. Test disconnected.")
    if tomllib.loads(raw.decode()).get('heart_rate') == name:
        print("This name is already set up. Start broadcasting before each workout.")
        return
    updated(raw, name)
    print("Workout Tracker will store heart rate during workouts. Its dashboard can show")
    print("that information to others on your local network. Use a trusted network.")
    if input(f'Save "{name}" in Workout Tracker? Type YES to save. ').strip() != "YES":
        print("No changes made.")
        return
    print("Original settings backed up at", save(path, raw, name))
    print("Quit and reopen Workout Tracker between workouts. Restart the watch broadcast")
    print("before each session. Tap Allow when the tracker connects after you start moving.")


if __name__ == '__main__':
    try:
        asyncio.run(main())
    except (KeyboardInterrupt, EOFError):
        print("\nStopped.")
    except TimeoutError:
        print("Timed out. Check watch sensor permissions and fit, then restart the broadcast.")
    except Exception as exc:
        print("Setup stopped.", str(exc) or type(exc).__name__)
