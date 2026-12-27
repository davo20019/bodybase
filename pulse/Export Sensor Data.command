#!/bin/zsh
cd "${0:A:h}" || exit 1
echo "This creates local copies of recorded sensor readings, excluding your journal."
../.venv/bin/python -B pulse_data.py --raw && open "$HOME/Library/Application Support/BodyReadout Health/exports"
