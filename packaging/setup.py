"""Builds the macOS app. Use packaging/install.sh rather than calling this directly."""
from setuptools import setup

from workout_tracker import __version__

setup(
    name="Workout Tracker",
    app=["main.py"],
    options={"py2app": {
        "packages": ["workout_tracker", "pulse_insights", "bleak", "rumps", "CoreBluetooth", "objc",
                     "pychromecast", "zeroconf", "androidtvremote2", "cryptography"],
        # A namespace package, which "packages" can't handle.
        "includes": ["_cffi_backend", "google.protobuf.message", "google.protobuf.internal.builder", "google._upb._message"],
        # Only the meal tools use Pillow, and they don't run in the app. Its libraries can't be signed again.
        "excludes": ["PIL"],
        "plist": {
            "CFBundleName": "Workout Tracker",
            "CFBundleIdentifier": "io.github.davo20019.workout-tracker",
            "CFBundleShortVersionString": __version__,
            "LSUIElement": True,
            "NSLocalNetworkUsageDescription": "Finds your TV so it can show your workout there.",
            "NSBonjourServices": ["_googlecast._tcp"],
            "NSBluetoothAlwaysUsageDescription":
                "Reads speed, power and other workout data from your bike and treadmill. It never controls them.",
        },
    }},
)
