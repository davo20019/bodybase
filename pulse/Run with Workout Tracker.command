#!/bin/zsh
cd "${0:A:h}" || exit 1
caffeinate -i ../.venv/bin/python -Bu tracker_wifi.py
read -r '?Press Return to close. '
