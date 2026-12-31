"""Command line: list workouts, scan for machines, or run without a menu bar."""
import argparse
import asyncio
import logging
import sys

from . import config, report


async def scan(seconds):
    from bleak import BleakScanner
    from .ble import FTMS, HR_SERVICE
    found = await BleakScanner.discover(timeout=seconds, return_adv=True)
    for dev, adv in sorted(found.values(), key=lambda x: -x[1].rssi):
        for service, kind in ((FTMS, "machine"), (HR_SERVICE, "heart rate")):
            if service in adv.service_uuids:
                print(f"{adv.rssi:>5}  {kind:<10}  {adv.local_name or dev.name}")


def main():
    from .device_sdk.cli import COMMANDS, main as devices
    if len(sys.argv) > 1 and sys.argv[1] in COMMANDS:
        return devices(sys.argv[1:])
    ap = argparse.ArgumentParser(prog="bodyreadout", epilog="Device SDK commands — " + ", ".join(COMMANDS))
    ap.add_argument("command", choices=["list", "scan", "run", "pair-tv", "sleep-setup", "mcp", "export", "nights", "updates"], nargs="?", default="list")
    ap.add_argument("--meal-analysis", action="store_true",
                    help="Enable meal photo and estimate tools on the BodyReadout MCP server")
    ap.add_argument("--phone-mirror", action="store_true",
                    help="Read desktop reports with partial phone copies and receipt times, without live or meal actions")
    ap.add_argument("--automatic", choices=["on","off"],help="Enable or disable daily GitHub release checks")
    args = ap.parse_args()
    if args.automatic and args.command != "updates":
        ap.error("--automatic requires updates")
    command = args.command
    if args.phone_mirror and (command != "mcp" or args.meal_analysis):
        ap.error("--phone-mirror requires mcp without --meal-analysis")
    if args.meal_analysis and command != "mcp":
        ap.error("--meal-analysis requires the mcp command")
    if command == "updates":
        from . import updates
        print(updates.command(args.automatic))
    elif command == "scan":
        asyncio.run(scan(15))
    elif command == "pair-tv":
        from .tv import pair
        name = config.load().tv or ap.error('add tv = "your TV\'s name" to config.toml first')
        asyncio.run(pair(name, lambda: input("Code shown on the TV: ").strip()))
        print("Paired. Quit and reopen the app.")
    elif command == "mcp":
        from . import ai
        if args.phone_mirror:
            ai.mirror_server().run()
        else:
            ai.run(meal_analysis=args.meal_analysis)
    elif command == "nights":
        from . import night
        print(night.text(night.nights()))
    elif command == "export":
        import json
        from . import ai
        print(json.dumps({"guide": ai.GUIDE, "summary": ai.training_summary(), "workouts": ai.list_workouts(365),
                          "sleep": ai.sleep_and_recovery(90)}, indent=1))
    elif command == "sleep-setup":
        from .health import token
        print("In the Health Connect to Webhook app, add this webhook:\n"
              f"  URL:     http://<this-computer's-address>:{config.load().web_port}/health\n"
              f"  Header:  X-Workout-Token\n  Value:   {token()}")
    elif command == "run":
        from .service import Service
        logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s")
        from . import updates
        updates.automatic(print)
        asyncio.run(Service(config.load()).run())
    else:
        # Read-only on purpose: the app may be recording with this database right now.
        from . import live
        path = config.data_dir() / "workouts.db"
        rows = live.recent(live.connect(path)) if path.exists() else []
        print("\n".join(report.line(w) for w in rows) or "No workouts yet")
