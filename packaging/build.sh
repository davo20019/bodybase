#!/bin/bash
# Build and verify the bundle without touching installed apps or services.
set -euo pipefail
cd "$(dirname "$0")"
PY="${1:-$(cd .. && pwd)/.venv/bin/python}"

rm -rf build dist
"$PY" setup.py -q py2app > build.log 2>&1 || { tail -30 build.log; exit 1; }
codesign --force --deep --sign - "dist/Workout Tracker.app" 2>> build.log

# Check that the new app can load everything before replacing the one that works.
RES="$PWD/dist/Workout Tracker.app/Contents/Resources"
LIB=$(echo "$RES"/lib/python3.*/)
PYTHONHOME="$RES" PYTHONPATH="$(echo "$RES"/lib/python3*.zip):$LIB:${LIB}lib-dynload" PYTHONNOUSERSITE=1 \
  "$RES/../MacOS/python" -S -c "import workout_tracker.app, workout_tracker.tv, sys
assert 'Contents/Resources' in workout_tracker.tv.__file__, workout_tracker.tv.__file__
import google.protobuf; assert 'Contents/Resources' in str(google.protobuf.__path__), google.protobuf.__path__"
