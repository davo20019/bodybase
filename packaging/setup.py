"""Builds the macOS app. Use packaging/install.sh rather than calling this directly."""
from setuptools import setup

from bodyreadout import __version__

setup(
    name="BodyReadout",
    app=["main.py"],
    options={"py2app": {
        "packages": ["bodyreadout", "pulse_insights", "bleak", "rumps", "CoreBluetooth", "objc",
                     "pychromecast", "zeroconf", "androidtvremote2", "cryptography"],
        # A namespace package, which "packages" can't handle.
        "includes": ["_cffi_backend", "google.protobuf.message", "google.protobuf.internal.builder", "google._upb._message"],
        # Only the meal tools use Pillow, and they don't run in the app. Its libraries can't be signed again.
        "excludes": ["PIL"],
        "plist": {
            "CFBundleName": "BodyReadout",
            "CFBundleIdentifier": "io.github.davo20019.bodyreadout",
            "CFBundleShortVersionString": __version__,
            "LSUIElement": True,
            "NSLocalNetworkUsageDescription": "Finds your TV so it can show your workout there.",
            "NSBonjourServices": ["_googlecast._tcp"],
            "NSBluetoothAlwaysUsageDescription":
                "Reads workout data from your fitness equipment and heart rate sensor. It never controls them.",
        },
    }},
)
