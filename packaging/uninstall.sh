#!/bin/bash
# Removes the app and login item. Your workouts and settings are kept.
LABEL=io.github.davo20019.workout-tracker
launchctl bootout "gui/$UID/$LABEL" 2>/dev/null
rm -f "$HOME/Library/LaunchAgents/$LABEL.plist"
rm -rf "$HOME/Applications/Workout Tracker.app"
echo "Removed. Your data is still in ~/Library/Application Support/Workout Tracker"
