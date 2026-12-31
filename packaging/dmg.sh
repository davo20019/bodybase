#!/bin/bash
# Make a drag-to-Applications disk image from the verified local Mac build.
set -euo pipefail
cd "$(dirname "$0")"
codesign --verify --deep --strict dist/BodyReadout.app
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
mkdir "$work/volume"
ditto dist/BodyReadout.app "$work/volume/BodyReadout.app"
ln -s /Applications "$work/volume/Applications"
hdiutil create -quiet -volname BodyReadout -srcfolder "$work/volume" -format UDZO "$work/BodyReadout.dmg"
hdiutil verify -quiet "$work/BodyReadout.dmg"
mv "$work/BodyReadout.dmg" dist/
echo "$PWD/dist/BodyReadout.dmg"
