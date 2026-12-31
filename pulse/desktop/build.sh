#!/bin/bash
# Compatibility entry point for the former standalone dashboard.
set -euo pipefail
cd "$(dirname "$0")/../../packaging"
exec bash install.sh --app-only
