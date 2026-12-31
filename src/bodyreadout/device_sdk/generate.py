"""Build a deterministic Android registry without runtime plugin loading."""
import json
from pathlib import Path
import shutil
import sys

if __package__:
    from .catalog import ROOT, STREAMS, catalog
else:  # Android builds need only the Python standard library.
    from catalog import ROOT, STREAMS, catalog


def generate(output, root=ROOT, *, simulation=False):
    devices = catalog(root)
    output.mkdir(parents=True, exist_ok=True)
    for stale in output.glob("Adapter_*.java"):
        stale.unlink()
    rows = []
    # Prefer the standard endpoint if equipment offers both standard and private streams.
    for d in devices.values():
        if d.simulator_only and not simulation:
            continue
        factory = "null"
        if d.profile in STREAMS:
            factory = "DeviceAdapter::standard"
        if d.custom:
            filename = d.adapter + ".java"
            shutil.copyfile(root / d.id / filename, output / filename)
            factory = d.adapter + "::new"
        fields = [json.dumps(v) for v in (d.id, d.name, d.profile, d.service, d.characteristic, d.extra)]
        fields.extend(["List.of(" + ", ".join(map(json.dumps, d.prefixes)) + ")", factory])
        rows.append("        new DeviceProfile(" + ", ".join(fields) + ")")
    (output / "DeviceRegistry.java").write_text("""package dev.loor.night;

import java.util.List;

// Generated from the Device SDK manifests.
final class DeviceRegistry {
    static final List<DeviceProfile> ALL = List.of(
""" + ",\n".join(rows) + "\n    );\n}\n", encoding="utf8")


if __name__ == "__main__":
    generate(Path(sys.argv[1]))
