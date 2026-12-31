#!/bin/bash
# Builds the app, installs it in ~/Applications, and starts it at login.
set -euo pipefail
cd "$(dirname "$0")"
PY="$(cd .. && pwd)/.venv/bin/python"
APP="$HOME/Applications/BodyReadout.app"
LABEL=io.github.davo20019.bodyreadout
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"

OLD="$HOME/Applications/BodyReadout Dashboard.app"
for path in "$APP" "$OLD"; do
    if [[ -e "$path" || -L "$path" ]]; then
        expected="$LABEL"
        if [[ "$path" == "$OLD" ]]; then expected="$LABEL-dashboard"; fi
        if [[ -L "$path" || $(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$path/Contents/Info.plist") != "$expected" ]]; then
            echo "An unrelated app is using $path. No changes made." >&2
            exit 1
        fi
    fi
done
if [[ "${2:-}" != --built ]]; then bash build.sh "$PY"; fi
codesign --verify --deep --strict dist/BodyReadout.app
mkdir -p "$HOME/Applications"
stage="$(mktemp -d "$HOME/Applications/.bodyreadout.XXXXXXXX")"
ditto dist/BodyReadout.app "$stage/BodyReadout.app"
codesign --verify --deep --strict "$stage/BodyReadout.app"
if [[ "${1:-}" != --app-only ]]; then
    launchctl bootout "gui/$UID/$LABEL" 2>/dev/null || true
fi
if [[ -d "$APP" ]]; then mv "$APP" "$stage/previous"; fi
if ! mv "$stage/BodyReadout.app" "$APP"; then
    if [[ -d "$stage/previous" ]]; then mv "$stage/previous" "$APP"; fi
    exit 1
fi
# Keep rollback copies outside Applications. Never touch user records or active transfers.
backup="$HOME/Library/Application Support/BodyReadout/App upgrades"
mkdir -p -m 700 "$backup"
archive="$(mktemp -d "$backup/previous.XXXXXXXX")"
if [[ -d "$stage/previous" ]]; then mv "$stage/previous" "$archive/BodyReadout.bundle-backup"; fi
if [[ -d "$OLD" ]]; then mv "$OLD" "$archive/Dashboard.bundle-backup"; fi
rmdir "$stage"
if [[ "${1:-}" == --app-only ]]; then
    echo "Installed $APP. Login settings unchanged."
    exit 0
fi
mkdir -p "$HOME/Library/LaunchAgents"

# KeepAlive: restart after a crash, but stay closed after Quit.
cat > "$PLIST" <<PLISTEND
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>$LABEL</string>
  <key>ProgramArguments</key><array><string>$APP/Contents/MacOS/BodyReadout</string><string>--background</string></array>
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
