#!/bin/bash
# Assemble and verify one movable Mac app, including the phone bridge.
set -euo pipefail
cd "$(dirname "$0")"
PY="${1:-$(cd .. && pwd)/.venv/bin/python}"
mkdir -p build dist
work="$(mktemp -d "$PWD/build/mac.XXXXXXXX")"
trap 'rm -r "$work"' EXIT
"$PY" setup.py -q py2app --dist-dir "$work" --bdist-base "$work/py2app" > build.log 2>&1 || { tail -30 build.log; exit 1; }
app="$work/BodyReadout.app"
root="$app/Contents"
RES="$root/Resources"
desktop="../pulse/desktop"
mkdir -p "$root/Helpers" "$work/BodyReadout.iconset"
swiftc -swift-version 5 -O -emit-library "$desktop/BodyReadoutDashboard.swift" "$desktop/Assistants.swift" -o "$root/Frameworks/BodyReadoutUI.dylib"
swiftc -swift-version 5 -O "$desktop/BodyReadoutTransfer.swift" -o "$root/Helpers/BodyReadoutTransfer"
swiftc -swift-version 5 -O "$desktop/AssistantRadio.swift" -o "$root/Helpers/BodyReadoutRadio"
swift "$desktop/icon.swift" "$work/BodyReadout.iconset"
iconutil -c icns "$work/BodyReadout.iconset" -o "$RES/BodyReadout.icns"
"$PY" resources.py "$RES"
LIB=$(echo "$RES"/lib/python3.*/)
PYTHONHOME="$RES" PYTHONPATH="$(echo "$RES"/lib/python3*.zip):$LIB:${LIB}lib-dynload" PYTHONNOUSERSITE=1 \
  "$root/MacOS/python" -B -S -c "import bodyreadout.app, bodyreadout.tv, sys
assert 'Contents/Resources' in bodyreadout.tv.__file__, bodyreadout.tv.__file__
import google.protobuf; assert 'Contents/Resources' in str(google.protobuf.__path__), google.protobuf.__path__"

codesign --force --deep --sign - "$app" 2>> build.log
mkdir -p "$work/check/tracker" "$work/check/health"
(
    cd "$work/check"
    export HOME="$PWD" BODYREADOUT_HOME="$PWD/tracker" BODYREADOUT_HEALTH_HOME="$PWD/health"
    unset PYTHONPATH PYTHONHOME CODEX_HOME CLAUDE_CONFIG_DIR
    "$root/MacOS/BodyReadout" --check-workers
    echo '{"action":"status"}' | "$root/MacOS/BodyReadout" --assistant-setup | grep -q '"status": "unpaired"'
    echo "Assistant setup verified. Checking the native dashboard."
    "$root/MacOS/BodyReadout" --check
)
codesign --verify --deep --strict "$app"
if [[ -e dist/BodyReadout.app ]]; then mv dist/BodyReadout.app "$work/previous.app"; fi
mv "$app" dist/
echo "$PWD/dist/BodyReadout.app"
