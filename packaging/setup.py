"""Builds the macOS app. Use packaging/install.sh rather than calling this directly."""
from pathlib import Path
import sys
from setuptools import setup

sys.path.insert(0, str(Path("../tools").resolve()))

from bodyreadout import __version__

setup(
    name="BodyReadout",
    app=["main.py"],
    options={"py2app": {
        "packages": ["bodyreadout", "pulse_insights", "bleak", "rumps", "CoreBluetooth", "objc",
                     "qrcode", "pychromecast", "zeroconf", "androidtvremote2", "cryptography"],
        # A namespace package, which "packages" can't handle.
        "includes": ["phone_assistants", "phone_mcp", "png", "wave", "statistics", "webbrowser",
                     "gzip", "select", "http.server", "getpass", "csv", "queue", "AppKit", "Foundation",
                     "_cffi_backend", "google.protobuf.message", "google.protobuf.internal.builder",
                     "google._upb._message"],
        # Only the meal tools use Pillow, and they don't run in the app. Its libraries can't be signed again.
        "excludes": ["PIL"],
        "plist": {
            "CFBundleName": "BodyReadout",
            "CFBundleIconFile": "BodyReadout.icns",
            "NSCameraUsageDescription": "Scans your BodyReadout phone pairing code locally.",
            "NSAppTransportSecurity": {"NSAllowsLocalNetworking": True},
            "CFBundleIdentifier": "io.github.davo20019.bodyreadout",
            "CFBundleShortVersionString": __version__,
            "LSUIElement": True,
            "NSLocalNetworkUsageDescription": "Connects to your phone for assistant access and history transfer, and finds your workout TV.",
            "NSBonjourServices": ["_googlecast._tcp"],
            "NSBluetoothAlwaysUsageDescription":
                "Connects to your trusted phone for assistant reports and reads fitness equipment and heart rate sensors.",
        },
    }},
)
