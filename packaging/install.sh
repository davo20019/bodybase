#!/bin/bash
# Builds the app, installs it in ~/Applications, and starts it at login.
set -euo pipefail
cd "$(dirname "$0")"
PY="$(cd .. && pwd)/.venv/bin/python"
APP="$HOME/Applications/Workout Tracker.app"
LABEL=io.github.davo20019.workout-tracker
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"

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

launchctl bootout "gui/$UID/$LABEL" 2>/dev/null || true
mkdir -p "$HOME/Applications" "$HOME/Library/LaunchAgents"
rm -rf "$APP"
ditto "dist/Workout Tracker.app" "$APP"
rm -rf build dist

# KeepAlive: restart after a crash, but stay closed after Quit.
cat > "$PLIST" <<PLISTEND
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>$LABEL</string>
  <key>ProgramArguments</key><array><string>$APP/Contents/MacOS/Workout Tracker</string></array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><dict><key>SuccessfulExit</key><false/></dict>
  <key>ThrottleInterval</key><integer>30</integer>
  <key>ProcessType</key><string>Interactive</string>
</dict></plist>
PLISTEND
for _ in 1 2 3 4 5; do
  launchctl bootstrap "gui/$UID" "$PLIST" 2>/dev/null && break
  sleep 1
done
launchctl print "gui/$UID/$LABEL" > /dev/null
echo "Installed and running. Look for the icon in the menu bar."
