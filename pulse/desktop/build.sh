#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
dir="$(mktemp -d)"
app="$dir/Pulse Night.app"
dest="$HOME/Applications/Pulse Night.app"
if [[ -e "$dest" ]] && [[ "$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$dest/Contents/Info.plist")" != "dev.loor.PulseNight" ]]; then
    echo "An unrelated application already uses that name." >&2
    exit 1
fi
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" "$dir/Pulse.iconset" "$HOME/Applications"
swiftc -swift-version 5 -O desktop/PulseNight.swift -o "$app/Contents/MacOS/PulseNight"
swift desktop/icon.swift "$dir/Pulse.iconset"
iconutil -c icns "$dir/Pulse.iconset" -o "$app/Contents/Resources/Pulse.icns"
../.venv/bin/python -B - "$app" <<'PY'
from pathlib import Path
import sys,plistlib
with (Path(sys.argv[1])/'Contents/Info.plist').open("wb") as f:
    plistlib.dump(dict(CFBundleName="Pulse Night", CFBundleExecutable="PulseNight",
        CFBundleIdentifier="dev.loor.PulseNight", CFBundlePackageType="APPL",
        CFBundleVersion="2",CFBundleShortVersionString="1.1",CFBundleIconFile="Pulse.icns",
        NSHighResolutionCapable=True,NSPrincipalClass="NSApplication",
        PulseProject=str(Path.cwd()),NSAppTransportSecurity=dict(NSAllowsLocalNetworking=True)),f)
PY
codesign --force --sign - "$app"
codesign --verify --strict "$app"
"$app/Contents/MacOS/PulseNight" --check
if [[ -e "$dest" ]]; then mv "$dest" "$dir/Previous.app"; fi
mv "$app" "$dest"
echo "$dest"
