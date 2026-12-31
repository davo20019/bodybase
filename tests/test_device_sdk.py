"""Exercise the contributor workflow in a disposable source tree."""
import json
import shutil
import subprocess

import pytest

from bodyreadout.device_sdk import catalog as sdk, cli
from bodyreadout.device_sdk.generate import generate


@pytest.fixture
def root(tmp_path):
    return shutil.copytree(sdk.ROOT, tmp_path / "integrations")


def update(folder, **values):
    file = folder / "manifest.json"
    file.write_text(json.dumps(json.loads(file.read_text()) | values))


def test_search_and_standard_profiles(root, capsys):
    cli.main(["list-integrations", "H10"], root)
    listing = capsys.readouterr().out
    assert "heart_rate" in listing and "polar_h10" in listing
    cli.main(["list-integrations", "accu chek guide"], root)
    assert "glucose_meter" in capsys.readouterr().out
    assert set(cli.EXAMPLES) == sdk.SIGNALS.keys()
    for profile in sdk.STREAMS:
        cli.main(["create-integration", "demo_" + profile, "--profile", profile], root)
        device = sdk.catalog(root)["demo_" + profile]
        assert device.profile == profile and device.simulator_only and not device.custom


@pytest.mark.parametrize("invalid", ["../escape", "", "1", "Bad", "a.b", "nul", "a" * 41])
def test_bad_ids(root, invalid):
    with pytest.raises(ValueError):
        cli.scaffold(root, invalid, "bike")


def test_no_overwrite_or_ambiguous_endpoint(root):
    original = (root / "bike/manifest.json").read_bytes()
    with pytest.raises(ValueError, match="exists"):
        cli.scaffold(root, "bike", "heart_rate")
    assert (root / "bike/manifest.json").read_bytes() == original
    with pytest.raises(ValueError, match="duplicates bike"):
        cli.scaffold(root, "alias_bike", "bike", service="1826", characteristic=sdk.uuid("2AD2"))
    assert not (root / "alias_bike").exists()


@pytest.mark.parametrize("changes", [
    {"permissions": ["raw"]}, {"tools": ["write"]}, {"custom": 1}, {"version": True},
    {"id": "changed"}, {"extra": "1234"}, {"profile": "polar_h10"}, {"service": "fake"},
    {"profile": "weight"}, {"name": '" + malicious()'}, {"simulator_only": False},
])
def test_reject_manifest(root, changes):
    folder = cli.scaffold(root, "bad", "rower")
    update(folder, **changes)
    with pytest.raises(ValueError):
        sdk.catalog(root)


def test_generated_registry_excludes_examples_and_prunes_stale_adapters(root, tmp_path):
    folder = cli.scaffold(root, "demo", "bike", True, "ee01", "ee02")
    out = tmp_path / "generated"
    registry = out / "DeviceRegistry.java"
    generate(out, root)
    assert "demo" not in registry.read_text() and not list(out.glob("Adapter_*.java"))
    update(folder, simulator_only=False)
    generate(out, root)
    assert "Adapter_demo::new" in registry.read_text()
    assert (out / "Adapter_demo.java").is_file() and not (out / "Example_demo.java").exists()
    shutil.rmtree(folder)
    generate(out, root)
    assert "demo" not in registry.read_text() and not list(out.glob("Adapter_*.java"))


def jdk17():
    if not shutil.which("javac"):
        return False
    version = subprocess.run(["javac", "-version"], text=True, capture_output=True)
    return version.returncode == 0 and any(
        line.startswith("javac ") and int(line.split()[1].split(".")[0]) >= 17
        for line in (version.stdout + version.stderr).splitlines())


@pytest.mark.skipif(not jdk17(), reason="Device harness requires JDK 17")
def test_new_adapters_reach_standard_parsers_and_grants(root):
    for profile in sdk.STREAMS:
        cli.scaffold(root, "generated_" + profile, profile, custom=True)
    devices = sdk.catalog(root)
    results = {r["profile"]: r for r in cli.simulate([devices["generated_" + p] for p in sdk.STREAMS], root)}
    assert results["heart_rate"]["synthetic"] == "bpm=75 rr_ticks=[1024]"
    assert results["heart_rate"]["permissions"] == ["cardiac_sensors", "live", "training"]
    assert results["plx"]["permissions"] == ["oximeter"]
    assert all(results[key]["permissions"] == ["live", "training"] for key in sdk.MACHINES)


@pytest.mark.skipif(not jdk17(), reason="Device harness requires JDK 17")
def test_bpm_only_sensor_never_needs_synthetic_rr(root):
    folder = cli.scaffold(root, "pulse_only", "heart_rate", True)
    fixture = folder / "Example_pulse_only.java"
    fixture.write_text("""package dev.loor.night;
final class Example_pulse_only implements DeviceSimulation.Example {
    public byte[] packet(byte[] standard){return new byte[]{0x42,0,75};}
    public String expected(String standard){return "bpm=75 rr_ticks=[]";}
}
""")
    result, = cli.simulate([sdk.catalog(root)["pulse_only"]], root)
    assert result["synthetic"] == "bpm=75 rr_ticks=[]"
