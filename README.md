# Bodybase

An open source, self-hosted home for your body's data, from the devices you already own.

It logs bike and treadmill workouts by itself: get on, move, get off, and it's saved. It can also compare your nights, using pulse, movement, snoring and blood oxygen. Any AI assistant that supports MCP can read it all, and can't change any of it.

| Device | What you get | Status |
|---|---|---|
| RENPHO R-Q002 exercise bike | Speed, distance, power, cadence, resistance | Works, used on real workouts |
| Treadmill with a FitShow FS-BT-C1 module | Speed, distance, incline, steps | Works, used on real workouts |
| Other Bluetooth bikes and treadmills (FTMS) | Whatever the machine reports | Should work, not tested |
| Google TV or Chromecast | Live workout screen | Works on one TV |
| Bluetooth heart rate sensors | Heart rate during workouts | Built, not tried on a real workout |
| Samsung Galaxy Watch8 (Wear OS) | Overnight pulse, movement, light | Works on one watch, app not published yet |
| Android phone | Snoring times, sleep stages from Health Connect | Works on one phone, app not published yet |
| A&D UA-651BLE blood pressure cuff | Blood pressure averages, morning and evening | Reader built, not tried on a real reading |
| RENPHO ES-CS20M scale | Weight over time | Reader built, not tried on a real reading |
| Bluetooth blood sugar meter | Fasting, meal and bedtime averages | Reader built, not tried on a real reading |
| Wellue O2Ring-S pulse oximeter | Blood oxygen every second | File reader built, not tried on a real recording |

- **Automatic.** No app to open and no start button for workouts.
- **Private.** Your data stays in files on your computer. No account, no cloud.
- **Read-only.** It never sends commands to your machine: no speed, incline, resistance, start or stop. A test enforces this.

Early days: tested on one Mac with two machines, a RENPHO R-Q002 bike and a treadmill with a FitShow FS-BT-C1 module. It should work with other bikes and treadmills that use the Bluetooth fitness standard (FTMS), but expect quirks.

This project used to be called Workout Tracker. The Mac app, the command and the data folder still use that name.

## Nights (experimental)

`workout-tracker nights` puts your nights side by side: sleep, brief wake-ups, sudden pulse jumps, possible snoring and oxygen drops, plus your own notes from `morning-notes.csv` in the data folder. It reads recordings from a watch app and a phone app that aren't published yet, and files from a Wellue O2Ring-S. The ring reader hasn't been tried with a real recording yet.

This is not a medical device. It can't detect or rule out sleep apnea or any other condition. Talk to a clinician about your results.

## Install (macOS)

Needs Python 3.11 or later, and a Mac that stays on near your machines.

```bash
python3 -m venv .venv
.venv/bin/pip install -e '.[dev,tv,ai]'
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

The menu bar icon shows connection status, the current workout, and the last one. It turns to ⚠️ if something needs your attention. `.venv/bin/workout-tracker` lists recent workouts.

**On a TV, tablet or phone:** open `http://<your-mac's-address>:8770` in a browser on the same network. It shows the current workout in numbers big enough to read from the bike, and the last workout when you're idle. Anyone on your network can see it, including heart rate, and could tap the strength buttons, so don't expose that port to the internet. For kilometres, add `units = "km"` to `config.toml`.

**History:** choose History in the menu bar, or open `http://<your-mac's-address>:8770/history` on your phone. It shows the past 12 weeks, and every workout in the week you tap.

**Real routes:** open `http://<your-mac's-address>:8770/routes` on your phone and pick one: Acadia's Park Loop Road, the Blue Ridge Parkway, or the Grand Canyon's Rim Trail. Your real distance moves you along it, and you pick up where you left off next time. Browsers with WebGL 2 show it in 3D. Many TVs can't, and show your numbers with the route's hills instead. This part needs the internet: the browser showing the page loads map pictures from USGS and AWS, which can see your network's address and the area of the route being viewed. To add a route, edit and run `tools/build_routes.py`.

**Heart rate from a watch or strap:** anything that broadcasts standard Bluetooth heart rate works. Run `workout-tracker scan` while it's broadcasting, and put its name in `config.toml` as `heart_rate`. It's used only during workouts.

**Sleep (Android):** the open source [Health Connect to Webhook](https://github.com/mcnaveen/health-connect-webhook) app (free as an APK from its GitHub releases, paid on the Play Store) can send your sleep, resting heart rate and HRV to the tracker over Wi-Fi. Run `workout-tracker sleep-setup` for the settings to enter. Everything else it sends is ignored.

**Ask any AI about your training:** `workout-tracker mcp` is a server for the [Model Context Protocol](https://modelcontextprotocol.io), a standard that many assistants support. It lets them read your workouts and sleep. It can't change anything or reach your machines. What an assistant reads goes to whichever AI provider it uses.

- **Claude Code:** `claude mcp add --scope user workouts -- /path/to/workout-tracker/.venv/bin/workout-tracker mcp`
- **Codex:** `codex mcp add workouts -- /path/to/workout-tracker/.venv/bin/workout-tracker mcp`
- **AIDaemon**, in `config.toml`:

  ```toml
  [mcp.workouts]
  command = "/path/to/workout-tracker/.venv/bin/workout-tracker"
  args = ["mcp"]
  read_only_tools = ["training_summary", "list_workouts", "workout_minutes", "sleep_and_recovery", "watch_recordings", "watch_minutes", "watch_raw", "compare_nights", "blood_pressure", "blood_sugar", "body_weight"]
  ```
- **New data:** an assistant can subscribe to the resource `bodybase://arrivals` to hear that something new was saved, such as a weigh-in. The announcement has no health values; the assistant asks for them with the tools above.
- **Other apps that run local MCP servers:** use the same command, with `mcp` as its only argument.
- **Assistants that can't run programs on your computer,** such as chat websites: run `workout-tracker export > workouts.json` and attach the file.

**Strength routine:** open `http://<your-mac's-address>:8770/strength` on your phone. It walks you through six exercises for a pair of 15 lb and a pair of 20 lb dumbbells, with the current set, rest timer and an animated figure on the TV. Tap how each set felt, and the next session adds a rep only if every set was done and none felt too hard. If you have an injury, list the joints to spare in `config.toml`, for example `avoid = ["elbow"]`, and exercises that load them are swapped or left out. The routine is in `strength.py`. It's a general beginner routine, not medical advice.

**Backups:** after each workout, a compressed copy is saved and checked, one per day. The newest 14 days are kept, plus one per month. By default the copies stay on the same disk, so set `backup_folder` in `config.toml` to another drive or a synced folder. To restore, quit the app, unzip a copy with `gunzip`, and put it back as `workouts.db` in the data folder (delete `workouts.db-wal` and `workouts.db-shm` first).

**On a Google TV, by itself:** add `tv = "Your TV's name"` to `config.toml`, run `workout-tracker pair-tv`, and type the code the TV shows. The page then opens when you start moving and closes 3 minutes after you finish. It opens only if the TV is off, on its home screen or on the screensaver, so it won't cover a game or a film. Turn this off, or open the page yourself, from the menu bar. The page is shown through [DashCast](https://github.com/madmod/dashcast), a free third-party Cast app. Pairing could also allow remote-control key presses, but the tracker only reads the TV's status.

**Other fitness apps:** while connected, a machine is usually hidden from apps like Zwift. Choose **Pause tracking** first. Tracking resumes by itself after 3 hours.

**What counts as a workout:** it ends after 60 seconds without pedaling, or 2 minutes with the belt stopped. Less than 20 seconds of movement is ignored.

## About the numbers

- **Bike calories** come from measured power, assuming 24% efficiency.
- **Treadmill calories** use the ACSM walking and running equations with speed, incline and your weight. The machine's own figure is saved separately.
- **Bike distance** is worked out from the speed the bike reports.
- **RENPHO bikes** also report their own distance, calories and finer power on a private channel, which is decoded in `renpho.py`. The bike's calories are saved separately, and run higher because it seems to assume 20% efficiency.
- **Steps** come from an undocumented FitShow field and are unconfirmed.

These are estimates, not medical data.

## Without a Mac

The Bluetooth and storage code has no macOS dependency, and `workout-tracker run` starts it without the menu bar. It hasn't been tested on Linux or a Raspberry Pi yet.

## Contributing

```bash
.venv/bin/python -m pytest
```

Keep it read-only. Remove heart rate, serial numbers and lifetime totals from any recordings you share.

MIT license.

Route data in `src/workout_tracker/routes` comes from [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors and is available under the ODbL, not the MIT License. [MapLibre GL JS](https://maplibre.org) is included under its own BSD license.
