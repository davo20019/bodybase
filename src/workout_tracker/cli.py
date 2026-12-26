"""Command line: list workouts, scan for machines, or run without a menu bar."""
import argparse
import asyncio
import logging

from . import config, report


async def scan(seconds):
    from bleak import BleakScanner
    found = await BleakScanner.discover(timeout=seconds, return_adv=True)
    for dev, adv in sorted(found.values(), key=lambda x: -x[1].rssi):
        if any(u.startswith("00001826-") for u in adv.service_uuids):
            print(f"{adv.rssi:>5}  {adv.local_name or dev.name}")


def main():
    ap = argparse.ArgumentParser(prog="workout-tracker")
    ap.add_argument("command", choices=["list", "scan", "run", "pair-tv"], nargs="?", default="list")
    command = ap.parse_args().command
    if command == "scan":
        asyncio.run(scan(15))
    elif command == "pair-tv":
        from .tv import pair
        name = config.load().tv or ap.error('add tv = "your TV\'s name" to config.toml first')
        asyncio.run(pair(name, lambda: input("Code shown on the TV: ").strip()))
        print("Paired. Quit and reopen the app.")
    elif command == "run":
        from .service import Service
        logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s")
        asyncio.run(Service(config.load()).run())
    else:
        # Read-only on purpose: the app may be recording with this database right now.
        from . import live
        path = config.data_dir() / "workouts.db"
        rows = live.recent(live.connect(path)) if path.exists() else []
        print("\n".join(report.line(w) for w in rows) or "No workouts yet")
