# BodyReadout

BodyReadout is an open-source, self-hosted health tracker for workouts, sleep and home measurements. Your computer automatically records workouts on compatible bikes, treadmills, rowers and ellipticals. Optional watch and phone apps add overnight recordings, sound events and home measurements. It calculates trends locally. You can review them yourself or connect an AI assistant through an MCP server that can read your data and show a short message during a workout.

[macOS](#quick-start-on-macos) · [Linux and Windows](#linux-and-windows) · [Releases](#releases-and-updates) · [Devices](#devices-and-data-sources) · [Night recording](#record-a-night) · [Metrics](#read-the-results) · [MCP](#connect-an-ai-assistant) · [Privacy](#privacy-and-storage)

## Choose a starting point

| I want to… | Start here |
| --- | --- |
| Track Bluetooth fitness equipment | Install **BodyReadout** on your computer. A phone and watch are optional. |
| Record sleep and review a timeline | Build **BodyReadout for Wear OS** and use **BodyReadout Dashboard** on your computer. Add the Android companion for sound events and Samsung imports. |
| Sync a cuff, meter or scale | Pair **BodyReadout for Android** with your computer, then open **Settings**. |
| Analyze existing data with an AI client | Start the local [BodyReadout MCP server](#connect-an-ai-assistant). No API key or AI service is required for the dashboard. |

On the Mac, **BodyReadout** is the menu bar tracker and **BodyReadout Dashboard** shows your nights and health data. The phone and watch apps are both called BodyReadout. The project was previously named Bodybase, with apps called Workout Tracker, Pulse Night and Workout Pulse. The Android package IDs and the pairing protocol keep their original identifiers so existing phones and watches stay paired.

## Quick start on macOS

Use Python 3.11 or newer. Run these commands from the repository root. The tracker needs Bluetooth access and a Mac that stays awake near the equipment.

```bash
python3 -m venv .venv
source .venv/bin/activate
python -m pip install -e '.[dev,tv,pulse,ai]'
```

If you only need the workout CLI, use `python -m pip install -e .` instead. The menu bar build uses the `dev` and `tv` extras.

### Connect a device

Run `packaging/install.sh` to build the menu bar app, install it in `~/Applications` and start it at login. For a terminal session, run `bodyreadout run` instead. Run one tracker at a time.

1. On the Mac, choose **Add new device…** in the menu bar. On other tracker computers open [Devices](http://localhost:8770/devices) and choose **Add new device**. Use your configured port if you changed it. The management page is local to the tracker computer.
   On a paired Android phone running version 1.31 or later, open **Settings → Connect new device → Add home equipment**. This uses the paired phone receiver on home Wi-Fi. The computer scans and records even when you initiate setup on Android.
2. Wake the equipment, start Bluetooth sharing and choose **Scan for fitness equipment** on the Mac. If it doesn't advertise its type, try **Show other Bluetooth devices**. Select **Check** beside your own equipment or tap the device on Android.
3. Choose a supported type if prompted, give it a name and click **Connect**. The tracker listens for data and shows the fields it actually receives. One Bluetooth heart rate source can be enabled at a time. It connects during machine workouts and recovery.

The tracker checks for standard Bluetooth Fitness Machine or Heart Rate notifications. Some devices require a manufacturer's app or a control command and won't stream data here. Tracking never controls the machine.

New selections are stored in `devices.json` in the private tracker folder. They reconnect by the computer's Bluetooth identifier. If the identifier changes, forget the device and scan again. The pencil button lets you rename or forget a device without deleting workout history. Existing `config.toml` devices keep their name matching and calibration. They can be disabled and re-enabled here. Changes in Devices take effect immediately.

For a supported cuff, meter, scale or CPAP machine, choose the accessory under **Add new device** on the Mac. Open the paired Android app within five minutes to confirm and finish the Bluetooth setup. You can also start directly in Android Settings. The Mac displays the last setup status shared by the phone while the tracker is running. Existing model limitations apply.

### Record away from home

Open **Today → Start workout** on Android. [Gym equipment and sync](pulse/README.md#gym-equipment-and-sync) work without a nearby Mac during recording. The phone remembers a gym machine for 48 hours after each workout by default and sends completed sessions to the paired receiver over Wi-Fi.

### Configure a machine

For manual setup, wake your equipment and run `bodyreadout scan`. Create or edit `~/Library/Application Support/BodyReadout/config.toml`. Replace the example name with the one shown by the scan. Add a separate `[[machines]]` block for each machine. Keep global settings **above** the first block.

```toml
units = "mi"                       # "mi" or "km"
# heart_rate = "MY-HR-SENSOR"      # optional Bluetooth heart rate source
# tv = "MY-TV"                     # optional Google TV
# backup_folder = "~/BodyReadout Backups"

[[machines]]
kind = "bike"                      # "bike", "treadmill", "rower" or "elliptical"
name = "MY-BIKE"
resistance_scale = 1.0             # adjust to match the bike display
```

### Start tracking

Restart the tracker after manually editing the configuration.

Start moving and look for the active session in the menu bar. The tracker saves a treadmill workout after two minutes with the belt stopped and other machine workouts after 60 seconds without movement. It ignores sessions with less than 20 seconds of movement. Run `bodyreadout list` to check recent sessions.

- **Other fitness apps** may need exclusive Bluetooth access. Choose **Pause tracking** to disconnect. Tracking resumes after three hours or when you select **Resume tracking**.
- **Removing the app** with `packaging/uninstall.sh` leaves your workouts and settings in place.

## Linux and Windows

The terminal service, web dashboard, private night viewer, phone and watch receivers and MCP server have experimental cross-platform support. The menu bar app, Swift launcher, login agents and macOS notifications remain Mac-only. Device Bluetooth behavior, sleep policies and automatic startup need verification on each system.

Use the source ZIP or a checkout. On Linux install Python 3.13 with venv support and BlueZ for local Bluetooth. From the repository root run

```sh
python3 -m venv .venv
. .venv/bin/activate
python -m pip install -e '.[ai,pulse,tv]'
bodyreadout list
```

On Windows use Python 3.13 or later for private directory permissions. Use an NTFS folder in your user account. In PowerShell run

```powershell
$env:PYTHONUTF8 = "1"
py -3.13 -m venv .venv
$env:Path = "$PWD\.venv\Scripts;$env:Path"
python -m pip install -e ".[ai,pulse,tv]"
bodyreadout list
```

Use these default locations for configuration and data. Keep them on a private local filesystem.

| Host | Tracker folder containing config.toml | Pulse archive |
| --- | --- | --- |
| Linux | `~/.local/share/bodyreadout` | `~/.local/share/bodyreadout-health` |
| Windows | `%LOCALAPPDATA%\BodyReadout\BodyReadout` | `%LOCALAPPDATA%\BodyReadout\BodyReadout Health` |

On Linux an absolute `XDG_DATA_HOME` replaces `~/.local/share`. For custom locations set `BODYREADOUT_HOME` and `BODYREADOUT_HEALTH_HOME` consistently for every process. Keep the data roots outside the checkout.

Run `bodyreadout run` and [connect your equipment](#connect-a-device) from the tracker computer. For overnight tracking [pair your devices](#set-up-once), then run `python pulse/host.py` in a separate activated terminal. Run `python pulse/review.py` to open the private browser view. Keep the host awake during collection. If testing only the browser, skip the tracker, Bluetooth and pairing steps.

## Releases and updates

[Releases](https://github.com/davo20019/bodyreadout/releases) use a shared version and list the corresponding phone and watch builds. Choose the portable source ZIP for a complete setup. The Python wheel alone omits the Pulse scripts. Verify SHA256SUMS before installation. See [the changelog](CHANGELOG.md), [contributing and release checks](CONTRIBUTING.md) and [security guidance](SECURITY.md).

Run `bodyreadout updates` for a one-time check. Use `bodyreadout updates --automatic on` to enable daily checks on the next tracker launch or `--automatic off` to disable them. The tracker requests public release metadata from GitHub without including your data. A newer version appears in the terminal or Mac menu. Installation stays manual.

## Devices and data sources

Support depends on the model, firmware, permissions and data shared by each source. Community Android builds use standard platform features. Private SDK builds add direct Samsung features. See the [build and pairing prerequisites](pulse/BUILD.md) for the separately licensed Samsung SDKs, local assets and signing requirements.

| Source | What BodyReadout records | Limits and setup |
| --- | --- | --- |
| RENPHO R-Q002 bike | Speed, cadence, resistance, power, distance and energy | Tested with this model. The tracker reads notifications and never controls the bike. |
| Treadmill with FitShow FS-BT-C1 | Speed, incline, distance, energy and available pulse | Step count is inferred from an undocumented field. The tracker never controls the belt. |
| Bluetooth FTMS bikes and treadmills | Available speed, cadence, resistance, power, incline, distance, energy and pulse | The fields vary by machine. |
| Bluetooth FTMS rowers and ellipticals | Stroke or step rate and available speed, distance, resistance, incline, power, energy and pulse | Tested with generated packets. Rowing speed comes from pace per 500 m. Without speed, distance uses changes in the machine counter when available. |
| BodyReadout on a Galaxy Watch, over Wi-Fi | Workout pulse and follow-up samples, with nothing to tap | Set up **Automatic workout heart rate** in the [Pulse guide](pulse/README.md#automatic-workout-heart-rate). It starts and stops with each workout. |
| Bluetooth heart rate watch or strap | Workout pulse and available follow-up samples | Set `heart_rate` to the advertised name. Keep sharing for 125 seconds after exercise. |
| Galaxy Watch8 with BodyReadout | Overnight pulse, motion, light, wrist contact, supported beat intervals and skin temperature | Spot oxygen and finger-contact ECG are separate, manual recordings. |
| Android phone with BodyReadout | Sound scores, optional replay audio and supported Samsung Health or Health Connect data | The microphone starts manually. Available sleep, HRV, oxygen, breathing and temperature detail varies. |
| [A&D UA-651BLE cuff](pulse/README.md#pixel-blood-pressure-cuff--ad-ua-651ble) | Blood pressure, pulse and irregularity flag when provided | Pair before measuring. The companion can subscribe and set the cuff clock. |
| [Meal photos](pulse/README.md#meal-photos) | First bite time, ingredient and nutrition estimates, glucose changes | Take or select up to four photos on the phone and type or speak a note. BodyReadout matches glucose locally. Enter details manually or use a [meal analysis agent](pulse/BUILD.md#meal-analysis-through-mcp). |
| [Accu-Chek Guide](pulse/README.md#accu-chek-guide-on-the-pixel) | Glucose in mg/dL and optional meal timing | Pair in Android first. The app requests new records and skips control tests. [Manual entry](pulse/README.md#pixel-manual-blood-sugar) is also available. |
| [RENPHO ES-CS20M scale](pulse/README.md#renpho-es-cs20m-on-the-pixel) | Stable weight in kg and available impedance data | Confirm the first reading and changes over 3 kg. A private profile enables [body composition estimates](pulse/README.md#body-composition-on-the-mac) on the Mac. |
| Wellue O2Ring-S | Oxygen and pulse from exported files | Experimental [file reader](src/bodyreadout/ring.py). No live ring connection. |

## Use the workout dashboard

**Use a trusted network.** The workout dashboard listens on port `8770` by default. Other people on the network can see workout information, including pulse, and use strength controls. Keep this port off the public internet.

Open `http://<mac-hostname>:8770` using the Mac’s local IP address or hostname. The main page shows live numbers and the last completed workout.

| Page | Use |
| --- | --- |
| `/history` | Review the past 12 weeks and open individual workouts. |
| `/routes` | Pick Acadia, the Blue Ridge Parkway or the Grand Canyon. Your distance advances the route and progress carries over. |
| `/strength` | Log dumbbell sets and effort. The TV shows the current exercise and rest timer. Use the global `avoid` setting to exclude exercises that load selected joints. |

For Google TV, set `tv` in the configuration, run `bodyreadout pair-tv`, enter the code shown on the TV and restart the tracker. Automatic display uses DashCast and checks TV activity before launching. You can also open the page manually.

Route maps load imagery from USGS and AWS. Those services can see the browser’s network address and the requested map area. The live numbers work independently of map imagery.

## Record a night

### Set up once

1. Follow the [companion build guide](pulse/BUILD.md). The watch and phone projects use JDK 17 and Android SDK 36. The Mac launcher is optional.
2. For a watch, place the signed `BodyReadoutWatch.apk` in `pulse/`, install Android platform tools, then run `python install_watch.py` there and choose Wi-Fi pairing. This provisions the receiver and saves its local address. Wireless debugging is only needed for setup and updates.
3. Install the signed phone app. From `pulse/` run `python host.py --address YOUR_LAN_IPV4 --pair-phone` on your computer. Open the generated PNG locally. It contains the address and public TLS certificate. Keep the separate eight-digit code private. It expires after 20 minutes.
4. Start `python host.py` to run both receivers on the configured address. Skip this if they are already running. In BodyReadout choose **Scan the code on your Mac**, scan your computer’s image, check the address and enter the code. The app’s **Mac** label refers to your paired computer on all platforms. Existing installations keep their pairing.

The watch uses TCP port `18772` and the phone uses `18773`. Allow them only on a trusted home network. Reserve a stable address for the computer and keep it awake. You can run just one receiver with `python wifi_receiver.py` or `python phone_receiver.py`. Avoid duplicate instances.

### At bedtime

- **Automatic watch recording** — In **BodyReadout on the watch → Sleep settings**, enable nightly recording and check for **On every night**. From 10 PM local time, two quiet, dark, on-wrist checks can start Night. The fallback begins at 11 PM if the watch is eligible. The watch queues data locally and normally uploads every 30 minutes and at the end.
- **Morning stop** — From 6 AM, sustained movement can end Night. The optional **Settings → Notice when I’m up** cue combines six uninterrupted minutes of unlocked screen time with recent wrist movement. Smart Night ends by 9 AM. Quiet reading can still be mistaken for sleep.
- **Sound and replay** — Start listening separately with everyone’s consent. **No audio** discards audio after processing. Select **Snoring clips** or **Full night** for optional encrypted replay on the Mac. Check for gaps after a connection loss. Smart Night never starts the microphone.
- **Health imports** — Choose the desired sources under **Settings** and review **Settings → Bring in new nights**. A manual oxygen spot check and Samsung’s overnight oxygen intervals are separate sources.

See the [BodyReadout guide](pulse/README.md) for sensor permissions, pairing, manual sessions, audio retention, breathing checks and troubleshooting.

### In the morning

Open **BodyReadout Dashboard** on the Mac or run `python pulse/review.py` from the repository root. Start with **Data quality** to check missing batches, wrist contact, audio gaps and battery use. Open **Timeline** to compare available signals and replay saved clips. Use **Trends** to compare nights, weeks and months.

Run `python pulse/morning.py` to refresh local reports after late imports. The nightly comparison selects the longest Night recording for each wake date. Short tests remain available under **Recordings**. The separate `bodyreadout nights` command summarizes nights alongside optional journal notes and ring exports.

For a separate live workout over watch Wi-Fi, use **Run with BodyReadout.command** in place of the regular tracker and standalone watch receiver. Switch between these modes only between sessions. For normal Bluetooth workouts, use the `heart_rate` setting.

## Read the results

BodyReadout keeps measured values, imported summaries and experimental estimates separate. A blank indicates missing or insufficient usable data. Check the observation counts before comparing time periods.

| Metric | How to interpret it |
| --- | --- |
| Overnight HRV | Compare RMSSD from the same source. Watch minutes, watch batches, shared HRV and experimental optical pulse variability have separate series. |
| Heart rate recovery | Pulse near the last movement minus pulse around 60 and 120 seconds later. Missing follow-up samples leave the corresponding result blank. |
| Sleep fragmentation | Counts labeled awake periods between consecutive sleep stretches. Missing stages and final waking do not count. |
| Movement and restlessness | Shows how many well-sampled minutes contained at least five moving seconds and groups adjacent active minutes. |
| Breathing variability | Standard deviation across at least five rates per source. Motion-based estimates are experimental. |
| Pulse waveform | Experimental optical cycle time and signal swing in device counts. Compare like-for-like recordings. [ECG research](pulse/ecg-research/README.md) has a separate viewer. |
| Oxygen decreases | Compares adjacent interval averages for falls of at least three percentage points. Interval averages cannot reveal the number or timing of brief dips. |
| Personal recovery | Experimental percentile using pulse, movement and same-source variability. Requires seven comparable prior nights in 30 days. |
| Longer-term trends | Medians and contributing nights over overlapping 7-, 30- and 90-day windows. |

[Calculation details and quality thresholds](pulse/BUILD.md#privacy-and-interpretation) explain which recordings qualify. Bike energy uses measured power and assumed 24% efficiency. Treadmill estimates use speed, grade and optional `weight_lb`. Device-reported totals are stored separately.

BodyReadout is a research and personal tracking project. It cannot diagnose or rule out sleep apnea, heart rhythm disorders or other medical conditions. The recovery estimate is not a training prescription.

## Connect an AI assistant

BodyReadout runs one local [Model Context Protocol](https://modelcontextprotocol.io) server over standard input and output. Of its 17 tools, 16 only read local data. The other, `show_on_workout_screen`, puts one short line on the workout screen for a minute. BodyReadout contains no AI: the assistant you connect does the thinking. An AI client can forward results to its model provider, including raw sensor readings if requested. Connect only clients you trust and restrict the tools they can call where supported.

Configure the client to launch the absolute path to `.venv/bin/bodyreadout` with the single argument `mcp`. For example, from the repository root, choose the command for your client.

```bash
codex mcp add bodyreadout -- "$PWD/.venv/bin/bodyreadout" mcp
```

```bash
claude mcp add --scope user bodyreadout -- "$PWD/.venv/bin/bodyreadout" mcp
```

| Question | Tools |
| --- | --- |
| What changed in my training? | `training_summary`, `list_workouts`, `workout_minutes`, `workout_recovery` |
| How is this workout going? | `live_workout`, `show_on_workout_screen` |
| How do my nights compare? | `compare_nights`, `pulse_nights`, `pulse_trends`, `sleep_and_recovery` |
| Which parts of a recording have usable data? | `watch_recordings`, `watch_minutes`, `watch_raw` |
| Which glucose readings line up with a meal? | `meal_glucose` returns food, estimated nutrients and matched readings. It excludes images and private notes. |
| Do I sleep differently after using my phone late? | `phone_use` returns time by day and app, unlocks, and use before and during measured sleep. Empty unless you turned it on. |
| How are my home measurements trending? | `blood_pressure`, `blood_sugar`, `body_weight` |

`pulse_nights` and `pulse_trends` read the Mac’s generated summary index. Refresh the report if their results are stale. `sleep_and_recovery` reads separately imported sleep and recovery records. The optional [Health Connect to Webhook](https://github.com/mcnaveen/health-connect-webhook) integration uses `bodyreadout sleep-setup`. Keep the printed token private.

### Optional meal analysis

For a trusted vision agent, add `--meal-analysis` to the existing BodyReadout command. One connection then offers reporting plus five tools to list, claim, retrieve, save and release meals. The same connection supports both arrival and meal notifications. Agents can only submit a first estimate for an active claim. They cannot overwrite reviewed meals.

BodyReadout runs no language model and makes no calls to a provider. The agent you choose can forward images to its provider. Check its processing and storage settings before enabling photo access. [Setup, permissions, queue and tool contract](pulse/BUILD.md#meal-analysis-through-mcp).

### Updates

Clients that support subscriptions can listen to `bodyreadout://arrivals`. Its `workout_now` is `running` or `ended`, so an assistant can start music with a workout: it changes after 20 seconds of movement, and 60 seconds (bike, rower or elliptical) or 120 seconds (treadmill) after the last. `bodyreadout://workout` changes when a workout starts, every 150 seconds and when it ends, so an assistant can coach without being asked. Notifications contain no health values. The client can request details separately. For a short message, `bodyreadout://latest/blood_sugar`, `bodyreadout://latest/blood_pressure` and `bodyreadout://latest/weight` each give the newest reading as one sentence.

<details>
<summary>AIDaemon configuration</summary>

Replace the path in your private client configuration. The `read_only_tools` list describes tool effects. It does not hide tools. Check the client’s access controls and model provider before connecting. To grant photo access to a trusted client, change the same entry to `args = ["mcp", "--meal-analysis"]`. Keep claim, release and save operations out of the read-only list. The client must provide the automation that handles new photos.

```toml
[mcp.bodyreadout]
command = "/absolute/path/to/bodyreadout/.venv/bin/bodyreadout"
args = ["mcp"]
watch = ["bodyreadout://arrivals"]
read_only_tools = ["live_workout", "training_summary", "list_workouts", "workout_minutes", "workout_recovery", "compare_nights", "pulse_nights", "pulse_trends", "sleep_and_recovery", "watch_recordings", "watch_minutes", "watch_raw", "blood_pressure", "blood_sugar", "body_weight", "phone_use"]
```

</details>

## Privacy and storage

| Location on macOS | Contents |
| --- | --- |
| `~/Library/Application Support/BodyReadout/` | `workouts.db`, configuration, workout backups and optional integrations |
| `~/Library/Application Support/BodyReadout Health/` | Watch sessions, phone imports, optional audio, home measurements, reports and pairing credentials |

The watch retains unacknowledged batches. The phone can queue readings locally until the Mac confirms delivery. **Saved on Mac** confirms receipt. It does not imply that every local copy has been erased.

- **Backups** cover the workout database. BodyReadout keeps the newest 14 days of copies and the last copy of each month. Configure `backup_folder` on a separate private drive and back up the BodyReadout Health folder separately. A synced folder shares its contents with the configured storage provider.
- **Restore** with the tracker stopped. Preserve the existing database and its WAL and SHM files together outside the active folder. Decompress the selected backup as `workouts.db` and restart the tracker.
- **Exports** contain personal information. `bodyreadout export` prints workout and imported sleep data as JSON. **Export Sensor Data.command** creates sensor exports under BodyReadout Health. Keep these files outside the checkout.

## Repository and contributing

| Path | Responsibility |
| --- | --- |
| [src/bodyreadout](src/bodyreadout) | Workout recording, local web dashboard, home readings and MCP |
| [src/pulse_insights](src/pulse_insights) | Shared overnight and post-workout calculations |
| [pulse/wear](pulse/wear) · [pulse/night-phone](pulse/night-phone) | Wear OS and Android applications |
| [pulse](pulse) · [pulse/desktop](pulse/desktop) | Host receivers, report generator, dashboard and native launcher |

Run the following from the repository root with the virtual environment active.

```bash
python -m pytest
(cd pulse && python -B -m unittest discover)
node pulse/ecg-research/test.js
python tools/check_pulse_sources.py
```

Use generated test inputs. Keep personal readings, real device captures, screenshots, reports, private design notes, local assistant instructions, pairing assets, signing keys and separately licensed SDKs out of Git. Inspect the staged diff before committing. Run `python tools/check_pulse_sources.py HEAD` to check reachable history as well. A clean staging check cannot certify older commits.

The two device replay tests now generate synthetic packets. Older Git history still includes device-derived recordings with modified fields.

Machine monitoring must remain read-only. Accessory protocols have their own narrowly scoped operations, such as requesting records or setting the cuff clock. Include protocol tests and preserve third-party notices when contributing a device integration.

## License

The project uses the [MIT license](LICENSE). Route data comes from [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors under the ODbL. [MapLibre GL JS](https://maplibre.org) uses its own BSD license. Third-party code and model licenses remain applicable. Samsung SDK binaries and personal provisioning assets are excluded.
