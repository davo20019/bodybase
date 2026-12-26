#!/bin/zsh
cd "${0:A:h}" || exit 1
export PATH="/opt/homebrew/share/android-commandlinetools/platform-tools:/opt/homebrew/bin:$PATH"
../.venv/bin/python -B install_watch.py
read -r '?Press Return to close. '
