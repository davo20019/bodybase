"""Copy only reviewed dashboard and history transfer sources into the signed app."""
from pathlib import Path
from shutil import copyfile
import sys

source = Path(__file__).resolve().parents[1] / 'pulse'
target = Path(sys.argv[1]) / 'pulse'
for name in """
    archive.py breath_compare.py cpap.py dashboard.py desktop_transfer.py device_bridge.py
    history_exchange.py host.py morning.py night_bridge.py night_signals.py optical_rate.py
    oxygen_data.py phone_archive.py phone_link.py phone_receiver.py pressure.py pulse_data.py
    reading_store.py replay.py review.py scale_data.py sound_data.py wifi_receiver.py
    workout_live.py wrist_timing.py third_party/renpho/body_metrics.py third_party/renpho/LICENSE
    morning.html review.html body.css body.js dashboard.css dashboard.js meal_view.css
    meal_view.js phone_use.js ecg-research/analysis.js ecg-research/viewer.js ecg-research/viewer.css
""".split():
    (target / name).parent.mkdir(parents=True, exist_ok=True)
    copyfile(source / name, target / name)
