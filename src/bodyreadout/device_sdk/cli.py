"""Scaffold and exercise Android integrations using only Python and JDK 17."""
import argparse
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from . import catalog as sdk
from .generate import generate

COMMANDS = ("list-integrations", "create-integration", "test-integration", "simulate-integration")
HERE = Path(__file__).resolve().parent
JAVA = HERE.parents[2] / "pulse/night-phone/app/src/main/java/dev/loor/night"
SOURCES = ("DeviceProfile", "DeviceAdapter", "FitnessData", "PolarH10", "EcgRecording",
           "Pressure", "QnScale", "Glucose", "MeterBatch", "PulseOximeter", "O2Ring",
           "RingSession", "RingSync")
# Synthetic wire examples and independent expectations. No saved measurements.
EXAMPLES = {
    "bike": ("0000e803", "km_per_hour=10.0"),
    "treadmill": ("0000e803", "km_per_hour=10.0"),
    "elliptical": ("000000e803", "km_per_hour=10.0"),
    "rower": ("0000280000", "strokes_per_min=20.0"),
    "heart_rate": ("104b0004", "bpm=75 rr_ticks=[1024]"),
    "polar_h10": ("00" * 10 + "ffffff020000", "microvolts=[-1, 2]"),
    "ua_651": ("02780050000000e8070101000000", "mmHg=120/80"),
    "glucose_meter": ("020100e807010100000064b001", "mg_dl=100"),
    "qn_scale": ("100bff1b5801000000008e", "kg=70.0"),
    "plx": ("0062004b00", "spo2=98.0 bpm=75.0"),
    "o2ring": ("00" * 5 + "0162004b" + "00" * 17, "spo2=98.0 bpm=75.0"),
    "air11": ("", "discovery only"),
}


def scaffold(root, key, profile, custom=False, service=None, characteristic=None):
    sdk.check_id(key)
    if bool(service) != bool(characteristic):
        raise ValueError("Provide both --service and --characteristic, or omit both for simulation")
    devices = sdk.catalog(root)
    if key in devices or (root / key).exists():
        raise ValueError(f"{key} already exists")

    def endpoint(value, role):
        return sdk.uuid(value) if value else sdk.placeholder(key, role)

    manifest = dict(version=1, id=key, name=key.replace("_", " ").title(), profile=profile,
                    service=endpoint(service, "service"), characteristic=endpoint(characteristic, "data"),
                    simulator_only=True, custom=custom)
    folder = root / key
    folder.mkdir()
    try:
        (folder / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf8")
        if custom:
            (folder / f"Adapter_{key}.java").write_text("""package dev.loor.night;

import java.util.Arrays;

// Replace this synthetic envelope with the documented device format.
// Return a standard packet for the chosen profile, or null on invalid input.
final class Adapter_KEY implements DeviceAdapter {
    public byte[] adapt(byte[] packet){
        if(packet.length<2||packet[0]!=0x42)return null;
        return Arrays.copyOfRange(packet,1,packet.length);
    }
}
""".replace("_KEY", "_" + key), encoding="utf8")
            (folder / f"Example_{key}.java").write_text("""package dev.loor.night;

// Generate synthetic input that should decode to the supplied standard packet.
// This file is compiled only by the offline harness.
final class Example_KEY implements DeviceSimulation.Example {
    public byte[] packet(byte[] standard){
        byte[] data=new byte[standard.length+1];
        data[0]=0x42;
        System.arraycopy(standard,0,data,1,standard.length);
        return data;
    }
}
""".replace("_KEY", "_" + key), encoding="utf8")
        sdk.catalog(root)
    except Exception:
        shutil.rmtree(folder)
        raise
    return folder


def simulate(devices, root):
    if not shutil.which("javac") or not shutil.which("java"):
        raise ValueError("Install JDK 17 and put javac and java on PATH")
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        env = dict(os.environ, BODYREADOUT_HOME=tmp, BODYREADOUT_HEALTH_HOME=tmp)
        access = subprocess.run([sys.executable, "-IB", HERE / "check_access.py"], cwd=tmp, env=env,
                                check=True, timeout=30, text=True, stdout=subprocess.PIPE)
        scopes = json.loads(access.stdout)
        generate(work, root, simulation=True)
        sources = [JAVA / (name + ".java") for name in SOURCES]
        fixtures = [root / d.id / f"Example_{d.id}.java" for d in devices if d.custom]
        subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-d", tmp,
                        *sources, *work.glob("*.java"), *fixtures, HERE / "DeviceSimulation.java"],
                       check=True, timeout=60)
        for d in devices:
            result = subprocess.run(["java", "-cp", tmp, "dev.loor.night.DeviceSimulation",
                                     d.id, *EXAMPLES[d.profile], str(d.custom)], check=True, timeout=10,
                                    text=True, stdout=subprocess.PIPE)
            signals = sdk.SIGNALS[d.profile]
            if not set(signals) <= scopes.keys():
                raise ValueError(f"{d.id} has no MCP reader for {sorted(set(signals) - scopes.keys())}")
            yield dict(id=d.id, profile=d.profile, simulator_only=d.simulator_only,
                       synthetic=result.stdout.strip(), signals=signals, permissions=sorted({scopes[s] for s in signals}))


def main(argv, root=sdk.ROOT):
    parser = argparse.ArgumentParser(prog="bodyreadout")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser(COMMANDS[0], help="search the compatibility catalog").add_argument("query", nargs="?", default="")
    create = commands.add_parser(COMMANDS[1], help="create a simulator-only adapter")
    create.add_argument("id")
    create.add_argument("--profile", choices=sdk.STREAMS, default="heart_rate")
    create.add_argument("--custom", action="store_true", help="include a Java decoder and a synthetic example")
    create.add_argument("--service")
    create.add_argument("--characteristic")
    test = commands.add_parser(COMMANDS[2], help="verify synthetic packets with JDK 17")
    group = test.add_mutually_exclusive_group(required=True)
    group.add_argument("id", nargs="?")
    group.add_argument("--all", action="store_true")
    commands.add_parser(COMMANDS[3], help="print a synthetic reading as JSON").add_argument("id")
    args = parser.parse_args(argv)
    try:
        devices = sdk.catalog(root)
        if args.command == COMMANDS[0]:
            def normalize(text):
                return re.sub(r"[\W_]", "", text.casefold())

            query = normalize(args.query)
            found = False
            for d in devices.values():
                terms = (d.id, d.name, d.profile, d.service, d.characteristic, *d.aliases, *d.prefixes)
                if any(query in normalize(term) for term in terms):
                    found = True
                    status = "simulation" if d.simulator_only else "stream" if d.profile in sdk.STREAMS else "native"
                    print(f"{d.id:<20} {d.name}  [{status}]  {d.service} / {d.characteristic}")
                    print(" " * 21 + (", ".join(sdk.SIGNALS[d.profile]) or "No MCP readers"))
            if not found:
                print("No catalog match. Check the device’s Bluetooth profile and UUIDs before adding an adapter.")
            return
        if not (JAVA / "DeviceProfile.java").exists():
            parser.error("Run in a source checkout after python -m pip install -e .")
        if args.command == COMMANDS[1]:
            folder = scaffold(root, args.id, args.profile, args.custom, args.service, args.characteristic)
            print(f"Created {folder} (simulation only)\nRun bodyreadout test-integration {args.id}")
            return
        if args.id is not None and args.id not in devices:
            parser.error("Unknown ID. Run bodyreadout list-integrations")
        selected = [devices[args.id]] if args.id else list(devices.values())
        for result in simulate(selected, root):
            if args.command == COMMANDS[3]:
                print(json.dumps(result))
            else:
                scopes = ", ".join(result["permissions"]) or "none"
                print(f"PASS {result['id']}  {result['synthetic']}  MCP permissions [{scopes}]")
    except (OSError, ValueError, subprocess.SubprocessError) as exc:
        parser.error(str(exc))
