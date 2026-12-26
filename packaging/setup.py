"""Builds the macOS app. Use packaging/install.sh rather than calling this directly."""
from setuptools import setup

from workout_tracker import __version__

setup(
    name="Workout Tracker",
    app=["main.py"],
    options={"py2app": {
        "packages": ["workout_tracker", "bleak", "rumps", "CoreBluetooth", "objc"],
        "plist": {
            "CFBundleName": "Workout Tracker",
            "CFBundleIdentifier": "io.github.davo20019.workout-tracker",
            "CFBundleShortVersionString": __version__,
            "LSUIElement": True,
            "NSBluetoothAlwaysUsageDescription":
                "Reads speed, power and other workout data from your bike and treadmill. It never controls them.",
        },
    }},
)
