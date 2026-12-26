# Workout Tracker

Logs your bike and treadmill workouts by itself. Get on, move, get off: it's saved.

- **Automatic.** No app to open and no start button.
- **Private.** Workouts stay in a SQLite file on your computer. No account, no cloud.
- **Read-only.** It never sends commands to your machine: no speed, incline, resistance, start or stop. A test enforces this.

Early days: tested on one Mac with two machines, a RENPHO R-Q002 bike and a treadmill with a FitShow FS-BT-C1 module. It should work with other bikes and treadmills that use the Bluetooth fitness standard (FTMS), but expect quirks.

## Install (macOS)

Needs Python 3.11 or later, and a Mac that stays on near your machines.

```bash
python3 -m venv .venv
.venv/bin/pip install -e '.[dev]'
packaging/install.sh
```

This puts the app in `~/Applications` and starts it at login. macOS asks for Bluetooth access the first time. While it runs, the app keeps the Mac from idle sleep. Closing a laptop's lid can still put it to sleep.

Then add your machines to `~/Library/Application Support/Workout Tracker/config.toml`:

```toml
weight_lb = 170              # optional, for treadmill calorie estimates

[[machines]]
kind = "bike"                # bike or treadmill
name = "MY-BIKE"             # its Bluetooth name
resistance_scale = 1.0       # multiply the raw value to match your display
```

`workout-tracker scan` lists nearby FTMS machines. On macOS, run it from a terminal that has Bluetooth access. Quit and reopen the app after editing.

`packaging/uninstall.sh` removes the app and keeps your data.

## Use

The menu bar icon shows connection status, the current workout, and the last one. `.venv/bin/workout-tracker` lists recent workouts.

**Other fitness apps:** while connected, a machine is usually hidden from apps like Zwift. Choose **Pause tracking** first. Tracking resumes by itself after 3 hours.

**What counts as a workout:** it ends after 60 seconds without pedaling, or 2 minutes with the belt stopped. Less than 20 seconds of movement is ignored.

## About the numbers

- **Bike calories** come from measured power, assuming 24% efficiency.
- **Treadmill calories** use the ACSM walking and running equations with speed, incline and your weight. The machine's own figure is saved separately.
- **Bike distance** is worked out from the speed the bike reports.
- **Steps** come from an undocumented FitShow field and are unconfirmed.

These are estimates, not medical data.

## Without a Mac

The Bluetooth and storage code has no macOS dependency, and `workout-tracker run` starts it without the menu bar. It hasn't been tested on Linux or a Raspberry Pi yet.

## Contributing

```bash
.venv/bin/python -m pytest
```

Keep it read-only. Remove heart rate and serial numbers from any recordings you share.

MIT license.
