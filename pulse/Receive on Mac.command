#!/bin/zsh
cd "${0:A:h}" || exit 1
caffeinate -i ../.venv/bin/python -Bu wifi_receiver.py --check
read -r '?Press Return to close. '
