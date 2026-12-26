#!/bin/zsh
cd "${0:A:h}" || exit 1
../.venv/bin/python -B connect_watch.py
read -r '?Press Return to close. '
