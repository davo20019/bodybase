# BodyReadout

BodyReadout is an open-source, local-first health monitoring platform. **Your Android phone is the hub, recorder and analysis engine** for your wearables, home health devices and workout equipment. It keeps your history in private app storage and compares readings across devices. In phone-only mode, you can record and review your data without a computer, cloud account or AI assistant.

[Android](#quick-start-on-android) · [Devices](#devices-and-data-sources) · [Night recording](#record-a-night) · [Metrics](#read-the-results) · [AI and MCP](#connect-an-ai-assistant) · [Privacy](#privacy-and-storage) · [macOS](#quick-start-on-macos) · [Linux and Windows](#linux-and-windows) · [Releases](#releases-and-updates)

## What your phone does

- **Connect.** Pair a blood pressure cuff, glucose meter, scale, pulse oximeter or workout machine over Bluetooth. Receive recordings from BodyReadout for Wear OS and import available sleep data from Samsung Health or Health Connect.
- **Record.** Capture a workout as you exercise, collect overnight oxygen and pulse from an O2Ring S, or save a reading when you use a home device. Each source has its own sampling rate and sync schedule.
- **Analyze.** Compare nights, match glucose readings to meals and review heart rate recovery after exercise. BodyReadout runs these calculations on the phone and shows where readings are missing.

If your cuff flags an irregular pulse, for example, open **Today → Blood pressure → Ring comparison**. BodyReadout shows the ring’s pulse and oxygen readings for the minute around the cuff reading and the minutes before and after. It shows how much of each minute had usable data. This comparison cannot confirm or rule out an arrhythmia.

## Quick start on Android

Choose the **phone-only preview** to keep your main history on Android. The [Android companion build](pulse/BUILD.md#android) sends records to a paired computer. You can also [run the desktop tracker independently](#quick-start-on-macos).

To build the preview from source, install JDK 17, Android SDK 36 and Python 3.13 on your build computer. From the repository root run

```sh
cd pulse
./gradlew -p night-phone -PphoneHost -PpublicBuild :app:assembleDebug
```

Install `night-phone/app/build/outputs/apk/debug/app-debug.apk` on your phone. **BodyReadout Preview** installs alongside the companion and starts with its own history. This community build excludes separately licensed device libraries. Check [device support](#devices-and-data-sources) before pairing.

| To begin | Open on your phone |
| --- | --- |
| Connect a home health device | **Settings → Your devices** and select the device type. Allow **Nearby devices** when prompted. |
| Record a workout | **Today → Start workout → Connect machine or pulse sensor**. Wake the machine and select it from the list. |
| Receive watch recordings | **Today → Phone server → Watch → Receive watch data**. Follow the [watch pairing steps](#record-a-night). |
| Review your history | **Today → Dashboard** for health records or **Today → Training** for workouts. |
| Back up your history | **Today → Phone server → Backups → Create encrypted backup**. |

You can [ask questions on the phone](#ask-bodyreadout-on-android) or [share selected reports with an external AI assistant](#share-from-an-android-phone). Sharing is optional.

## Quick start on macOS

The Mac can record workouts on compatible bikes, treadmills, rowers and ellipticals without a phone or watch. Move **BodyReadout.app** to Applications before opening it. The menu bar gives you access to **Dashboard**, history transfer and **AI Assistants**. The app includes its own Python runtime.

To build from source, use Python 3.11 or newer and Xcode command-line tools. Run these commands from the repository root. The tracker needs Bluetooth access and a Mac that stays awake near the equipment.

```bash
python3 -m venv .venv
source .venv/bin/activate
python -m pip install -e '.[dev,tv,pulse,ai]'
```

If you only need the workout CLI, use `python -m pip install -e .` instead. The Mac build uses the `dev`, `pulse` and `tv` extras. Use `packaging/install.sh --app-only` to install without changing login settings.

### Connect a device

Run `packaging/install.sh` to build the menu bar app, install it in `~/Applications` and start it at login. For a terminal session, run `bodyreadout run` instead. Run one tracker at a time.

1. On the Mac, choose **Add new device…** in the menu bar. On other tracker computers open [Devices](http://localhost:8770/devices) and choose **Add new device**. Use your configured port if you changed it. The management page is local to the tracker computer.
   In the paired Android companion, open **Settings → Your devices → Connect a device → Add home equipment**. This uses the paired phone receiver on home Wi-Fi. The computer scans and records even when you initiate setup on Android.
2. Wake the equipment, start Bluetooth sharing and choose **Scan for fitness equipment** on the Mac. If it doesn't advertise its type, try **Show other Bluetooth devices**. Select **Check** beside your own equipment or tap the device on Android.
3. Choose a supported type if prompted, give it a name and click **Connect**. The tracker listens for data and shows the fields it actually receives. One Bluetooth heart rate source can be enabled at a time. It connects during machine workouts and recovery.

The tracker checks for standard Bluetooth Fitness Machine or Heart Rate notifications. Some devices require a manufacturer's app or a control command and won't stream data here. Tracking never controls the machine.

New selections are stored in `devices.json` in the private tracker folder. They reconnect by the computer's Bluetooth identifier. If the identifier changes, forget the device and scan again. The pencil button lets you rename or forget a device without deleting workout history. Existing `config.toml` devices keep their name matching and calibration. They can be disabled and re-enabled here. Changes in Devices take effect immediately.

For a supported cuff, meter, scale or CPAP machine, choose the accessory under **Add new device** on the Mac. Open the paired Android app within five minutes to confirm and finish the Bluetooth setup. You can also start directly in Android Settings. The Mac displays the last setup status shared by the phone while the tracker is running. Existing model limitations apply.

### Record away from home

Open **Today → Start workout** on Android. [Gym recording](pulse/README.md#gym-equipment-and-sync) works without a nearby Mac. The phone remembers a gym machine for 48 hours after each workout by default. In phone-only mode, review completed sessions under **Training**. The companion sends them to the paired computer over Wi-Fi.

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

BodyReadout was previously named Bodybase, with apps called Workout Tracker, Pulse Night and Workout Pulse. The Android package IDs and the pairing protocol keep their original identifiers so existing phones and watches stay paired.

[Releases](https://github.com/davo20019/bodyreadout/releases) use a shared version and list the corresponding phone and watch builds. Choose the portable source ZIP for a complete setup. The Python wheel alone omits the Pulse scripts. Verify SHA256SUMS before installation. See [the changelog](CHANGELOG.md), [contributing and release checks](CONTRIBUTING.md) and [security guidance](SECURITY.md).

Run `bodyreadout updates` for a one-time check. Use `bodyreadout updates --automatic on` to enable daily checks on the next tracker launch or `--automatic off` to disable them. The tracker requests public release metadata from GitHub without including your data. A newer version appears in the terminal or Mac menu. Installation stays manual.

## Devices and data sources

**Have another device?** Try the built-in Bluetooth scan first. The [Device SDK guide](CONTRIBUTING.md#device-sdk) includes a prompt for coding agents, a compatibility search and an offline simulator. Compatible models share measurement readers and permissions.

Support depends on the model, firmware, permissions and data shared by each source. Community Android builds use standard platform features. Private SDK builds add direct Samsung features. See the [build and pairing prerequisites](pulse/BUILD.md) for the separately licensed Samsung SDKs, local assets and signing requirements.

| Source | What BodyReadout records | Limits and setup |
| --- | --- | --- |
| RENPHO R-Q002 bike | Speed, cadence, resistance, power, distance and energy | Tested with this model. The tracker reads notifications and never controls the bike. |
| Treadmill with FitShow FS-BT-C1 | Speed, incline, distance, energy and available pulse | Step count is inferred from an undocumented field. The tracker never controls the belt. |
| Bluetooth FTMS bikes and treadmills | Available speed, cadence, resistance, power, incline, distance, energy and pulse | The fields vary by machine. |
| Bluetooth FTMS rowers and ellipticals | Stroke or step rate and available speed, distance, resistance, incline, power, energy and pulse | Tested with generated packets. Rowing speed comes from pace per 500 m. Without speed, distance uses changes in the machine counter when available. |
| BodyReadout on a Galaxy Watch | [All-day pulse](pulse/README.md#all-day-heart-rate-with-the-phone-server) and workout heart rate | For phone recording, turn on **Receive watch data**. For computer workouts, see [Automatic workout heart rate](pulse/README.md#automatic-workout-heart-rate). |
| [Polar H10](pulse/README.md#sharing-sensor-readings-with-assistants) | Chest ECG and measured RR intervals when available | Use Chest ECG on the phone. Sharing with a trusted assistant requires separate permission. |
| Bluetooth heart rate watch or strap | Workout pulse and available follow-up samples | On Android, choose **Connect machine or pulse sensor** in phone-only mode. On a computer, set `heart_rate` to the advertised name. Keep sharing for 125 seconds after exercise. |
| Galaxy Watch8 with BodyReadout | Overnight pulse, motion, light, wrist contact, supported beat intervals and skin temperature | Spot oxygen and finger-contact ECG are separate, manual recordings. |
| Android phone with BodyReadout | Sound scores, optional replay audio and supported Samsung Health or Health Connect data | Start listening manually or enable **Follow watch** for scores only. Available sleep, HRV, oxygen, breathing and temperature detail varies. |
| [A&D UA-651BLE cuff](pulse/README.md#pixel-blood-pressure-cuff--ad-ua-651ble) | Blood pressure, pulse and irregularity flag when provided | Pair before measuring. The companion can subscribe and set the cuff clock. |
| [Meal photos](pulse/README.md#meal-photos) | First bite time, ingredient and nutrition estimates, glucose changes | Take or select up to four photos on the phone and type or speak a note. BodyReadout matches glucose locally. Enter details manually or use a [meal analysis agent](pulse/BUILD.md#meal-analysis-through-mcp). |
| [Accu-Chek Guide](pulse/README.md#accu-chek-guide-on-the-pixel) | Glucose in mg/dL and optional meal timing | Pair in Android first. The app requests new records and skips control tests. [Manual entry](pulse/README.md#pixel-manual-blood-sugar) is also available. |
| [RENPHO ES-CS20M scale](pulse/README.md#renpho-es-cs20m-on-the-pixel) | Stable weight in kg and available impedance data | Confirm the first reading and changes over 3 kg through 10 kg. Larger changes stay on the phone for silent review. A private profile enables [body composition estimates](pulse/README.md#body-composition) on the phone or Mac. |
| [Bluetooth pulse oximeters](pulse/README.md#bluetooth-pulse-oximeters) | Live oxygen and pulse on Android | Experimental support for standard Bluetooth PLX and Wellue O2Ring S. Encrypted O2Ring S sessions need a [build with the Viatom SDK](pulse/BUILD.md#o2ring-s-firmware-support). Only O2Ring S supports recording downloads. |
| [ResMed AirSense 11](pulse/README.md#resmed-air11-on-the-pixel) | Live CPAP signals and available nightly summaries | Experimental Bluetooth support. Pairing can displace myAir. Read the pairing warning before connecting. |

## Use the workout dashboard

On Android, open **Today → Training** for workout history, strength training, routes or the live workout display.

**Use a trusted network for the desktop dashboard.** It listens on port `8770` by default. Other people on the network can see workout information, including pulse, and use strength controls. Keep this port off the public internet.

Open `http://<mac-hostname>:8770` using the Mac’s local IP address or hostname. The main page shows live numbers and the last completed workout.

| Page | Use |
| --- | --- |
| `/history` | Review the past 12 weeks and open individual workouts. |
| `/routes` | Pick Acadia, the Blue Ridge Parkway or the Grand Canyon. Your distance advances the route and progress carries over. |
| `/strength` | Log dumbbell sets and effort. The TV shows the current exercise and rest timer. Use the global `avoid` setting to exclude exercises that load selected joints. |

For Google TV, set `tv` in the configuration, run `bodyreadout pair-tv`, enter the code shown on the TV and restart the tracker. Automatic display uses DashCast and checks TV activity before launching. You can also open the page manually.

Route maps load imagery from USGS and AWS. Those services can see the browser’s network address and the requested map area. The live numbers work independently of map imagery.

## Record a night

### Use your phone as the recorder

1. Install [BodyReadout for Android](#quick-start-on-android) and [BodyReadout for Wear OS](pulse/BUILD.md#android). For initial pairing, connect both devices to the same private Wi-Fi network.
2. On the phone, open **Today → Phone server → Watch** and tap **Receive watch data**. On the watch, choose **Pair phone** or **Mac paired → Switch to phone**.
3. Tap **Scan watch code** on the phone, scan the watch’s QR code and approve pairing on both devices. Keep the receiver on. Once paired, the watch can also sync over Bluetooth.

If you only want oxygen and pulse from an O2Ring S, you can skip the watch. Follow the [oximeter setup](pulse/README.md#bluetooth-pulse-oximeters) and enable automatic sync or download the recording in the morning.

### Set up once

Use these steps if you want a **computer** to receive the recordings. For phone-only recording, skip to [At bedtime](#at-bedtime).

1. Follow the [companion build guide](pulse/BUILD.md). The watch and phone projects use JDK 17 and Android SDK 36. The Mac launcher is optional.
2. For a watch, place the signed `BodyReadoutWatch.apk` in `pulse/`, install Android platform tools, then run `python install_watch.py` there and choose Wi-Fi pairing. This provisions the receiver and saves its local address. Wireless debugging is only needed for setup and updates.
3. Install the signed phone app. From `pulse/` run `python host.py --address YOUR_LAN_IPV4 --pair-phone` on your computer. Open the generated PNG locally. It contains the address and public TLS certificate. Keep the separate eight-digit code private. It expires after 20 minutes.
4. Start `python host.py` to run both receivers on the configured address. Skip this if they are already running. In BodyReadout choose **Scan the code on your Mac**, scan your computer’s image, check the address and enter the code. The app’s **Mac** label refers to your paired computer on all platforms. Existing installations keep their pairing.

The watch uses TCP port `18772` and the phone uses `18773`. Allow them only on a trusted home network. Reserve a stable address for the computer and keep it awake. You can run just one receiver with `python wifi_receiver.py` or `python phone_receiver.py`. Avoid duplicate instances.

### At bedtime

- To **record automatically** on the watch, choose **Sleep settings → Record nightly** and check for **Every night**. From 10 PM local time, two quiet, dark, on-wrist checks can start Night. The fallback begins at 11 PM if the watch is eligible. The watch queues recordings locally and syncs them when recording stops, while charging or when storage runs low.
- From 6 AM, sustained movement can **end the night recording**. On the phone, **Settings → Automatic tracking → Stop when I wake up** lets morning phone activity help end the recording. Quiet reading can still be mistaken for sleep.
- Before **recording sound**, get everyone’s consent to use the microphone. In **Sleep**, start listening manually and choose **No audio**, **Snoring clips** or **Full night**. Saved audio is encrypted on the phone or paired computer. In phone-only mode, **Sleep → Follow watch** lets the watch start and stop listening automatically and saves sound scores only.
- To **import sleep data** on Android 14 or later, open **Settings → Samsung Health → Import nights automatically** and choose which readings to import. A manual oxygen spot check and Samsung’s overnight oxygen intervals are separate sources.

See the [BodyReadout guide](pulse/README.md) for sensor permissions, pairing, manual sessions, audio retention, breathing checks and troubleshooting.

### In the morning

Open **Today → Dashboard** on the phone that received the recordings. For recordings stored on a computer, open **BodyReadout → Dashboard** on the Mac or run `python pulse/review.py` from the repository root. Start with **Data quality** to check missing batches, wrist contact, audio gaps and battery use. Open **Timeline** to compare available signals and replay saved clips. Use **Trends** to compare nights, weeks and months.

The nightly comparison selects the longest Night recording for each wake date. Short tests remain available under **Recordings**. On a computer, run `python pulse/morning.py` to refresh reports after late imports. The separate `bodyreadout nights` command summarizes nights alongside optional journal notes and ring exports.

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

### Ask BodyReadout on Android

**Settings → AI assistants → Gemini Nano** controls the on-device assistant. It’s enabled by default. If Android needs a download, open **Today → Set up Ask BodyReadout**, connect to unmetered Wi-Fi and tap **Download Gemini Nano**. The download may take several GB. **Not now** skips setup. You can return to Settings later or use **Test Gemini Nano** to check a sample question.

Open **Today → Ask BodyReadout** and type, tap a suggestion or tap the microphone. On supported phones, Android transcribes your voice on the device. Review or edit your words, then tap Send. BodyReadout doesn’t save dictation audio. Tap the source below an answer to check the dates and records. **Browse all reports** opens the manual options. With AI off or unavailable, use **Today → Find a report**.

The companion checks the latest readings on Today. In phone server mode, Gemini Nano can choose local tools for sleep, pulse, workouts, phone use, weight, pressure, blood sugar by timing and meal estimates. Try “How did my workouts and sleep change over the last 10 days?” followed by “What about the last 3 weeks?” A question can cover up to three measures, with up to 90 days of history including any comparison period. Some questions and combinations aren’t supported. Suggestions help with routines and tracking. BodyReadout can’t give medical advice.

BodyReadout calculates results on the phone using the same read-only functions as the phone’s MCP server. Gemini Nano can use your question, follow-up context and selected results to explain them on the device. Google’s [ML Kit](https://developers.google.com/ml-kit/terms) collects usage and performance metrics.

**Settings → AI assistants → Remember last chat** keeps the last question, answer and sources encrypted on the phone. Turn it off to clear them, or press and hold **Ask BodyReadout** for a temporary chat.

**Settings → AI assistants → Connected assistants** opens the phone server’s list of clients such as ChatGPT Desktop and Codex. Their sharing permissions are separate from Gemini Nano. Ask BodyReadout doesn’t forward questions to those assistants.

### Share from an Android phone

1. On the Mac, open **BodyReadout → AI Assistants**. Connect the Mac and phone to the same private Wi-Fi.
2. On the phone, open **Phone server → Sharing**. Choose **Trust a Mac** for ongoing read-only access and tap **Pair Mac** after choosing permissions. For temporary access choose **AI assistant** and tap **Start session**. Keep Sharing open until pairing finishes.
3. Scan the phone QR code with the Mac camera or enter the address, fingerprint and one-time code within two minutes. Choose **Pair phone**.
4. Choose **Connect** for each trusted assistant. The Mac can configure Codex, Claude Code and Claude Desktop. For AIDaemon it uses an existing `~/.aidaemon/config.toml` or offers settings to copy. Reopen the client or refresh its MCP servers.
5. For ChatGPT Desktop, **Connect** installs the local plugin on supported Macs. Open a new local chat. If you see **Save plugin** instead, import the ZIP in Plugins if your account supports it, then choose **Allow**. The file includes your app path, so keep it private. Other local MCP clients can use **Copy setup** and **Allow**.

If you already installed the [BodyReadout plugin](https://github.com/davo20019/bodyreadout-plugin) from the [davo20019 marketplace](https://github.com/davo20019/plugins), choose **ChatGPT Desktop** for the OpenAI plugin or **Claude Code** for the Claude plugin. Use one connection per client. You can skip the marketplace when you connect directly from the Mac app.

Your phone supplies the reports. Each enabled assistant can request any report you approved and may send results to its AI provider. Only enable clients you trust on a Mac you control. **Disconnect** blocks a client through this bridge. The Mac stores its credential privately in Application Support, separate from the client settings.

**Trusted Mac** remembers one computer. Pairing starts with your choice of read-only permissions. Open **Phone server → Sharing → Edit permissions** on the phone to change them without pairing again. **All reports** selects only the read-only options. You can separately allow meal analysis or public workout messages. Confirm these choices with **Allow and save**. Changes apply to all assistants enabled on this Mac, including assistants you connect later. Removed permissions take effect on the phone immediately. Refresh the assistant’s MCP connection to discover new tools.

**Cuff comparisons** is a separate read-only permission. On the phone, **Today → Blood pressure** automatically matches each irregular pulse flag with nearby ring data. Enable **Cuff comparisons** under **Edit permissions** to share those flagged readings and three one-minute summaries with your trusted Mac. Use `cuff_ring_comparison` with offset 0 for the newest flag and follow `next_offset` for older flags. [How the app compares readings](pulse/README.md#pixel-blood-pressure-cuff--ad-ua-651ble).

**Ring coverage** is an optional read-only phone permission. Under **Edit permissions**, select it to let an assistant check when the phone missed readings and how many seconds a finished O2Ring S file supplied. The `ring_coverage` tool accepts a start time and an exclusive end time with UTC offsets. It shares times and counts only. A second counts as recovered when the file supplies at least one valid measurement. The report also counts seconds with both measurements.

**Live oximeter** gives read-only access to the phone’s current Bluetooth oxygen saturation, pulse, contact and connection status. Select it in **Edit permissions** and refresh the assistant’s MCP connection. Use **View live readings** or enable automatic O2Ring S sync on the phone. Ask for `live_oximeter` to see the latest reading and up to two minutes of recent samples. With live workout access too, `live_workout` includes a separate oximeter snapshot during a workout. Compare the two timestamps before relating ring pulse or oxygen to treadmill speed, incline and workout heart rate.

Open **Phone server → AI clients** to see which assistants the Mac has enabled and when each last requested data this session. **Connected** means the client checked in within 90 seconds. Requests can include automatic checks. To refresh the list or disconnect an individual client, open **AI Assistants** on the Mac.

**Meal analysis** lets an assistant retrieve pending photos and shared notes, send them to its provider, and save estimates. The **Meals and glucose** report alone only reads results. Permission does not start a model. Ask a connected vision assistant to analyze pending meals or configure a worker that uses this phone’s queue. A worker watching the Mac’s own meal folder does not process phone-only meals.

The phone shows a notification while the service runs. **Pause access** stops requests without losing the pairing. Editing while paused leaves access paused. After restarting the phone, tap **Resume access**. To restore the Wi-Fi fallback after a network change, pause and resume on private Wi-Fi. If the address changes, enter the address shown in Sharing under **Update address** on the Mac. **Revoke Mac** on the phone invalidates the credential for every assistant. **Forget phone** on the Mac only deletes the local connection.

**Bluetooth first for trusted assistants**. Pair once on private Wi-Fi. Allow Nearby devices on the phone and Bluetooth for BodyReadout on the Mac. On an existing pairing, open **Phone server → Sharing**, pause and resume access once if Bluetooth is missing. The phone advertises a service and channel while sharing. There is no separate system pairing step. The Mac app tries Bluetooth Low Energy first for assistant requests. It verifies the phone certificate over either connection before sending the existing access token. If Bluetooth is unavailable, the app uses the saved private Wi-Fi endpoint and retries Bluetooth after a short delay. An interrupted write with an unknown outcome is never replayed automatically.

The phone shows available connections. **AI Assistants** on the Mac shows which connection the latest check used. To refresh a changed Wi-Fi address, resume sharing on the phone and enter the displayed address and port under **Update address** on the Mac. Pause and revoke apply to both transports. Temporary sessions, desktop history transfer and the standalone Wi-Fi pairing script still use Wi-Fi.

**Temporary access** ends when you tap **Stop sharing**, leave Sharing or reach 15 minutes. Start a new session to reconnect. The permissions you select for this session do not change the trusted Mac.

### Use reports stored on the computer

BodyReadout runs a local [Model Context Protocol](https://modelcontextprotocol.io) server over standard input and output. Its reports only read local data. The `show_on_workout_screen` tool puts one short line on the workout screen for a minute. The desktop server relies on the assistant you connect. An AI client can forward results to its model provider, including raw sensor readings if requested. Connect only clients you trust and restrict the tools they can call where supported.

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
| What did the O2Ring record before or after the watch stopped? | `ring_recordings` lists finished files. `ring_raw` returns one-second oxygen, pulse and quality flags. |
| Which glucose readings line up with a meal? | `meal_glucose` returns food, estimated nutrients and matched readings. It excludes images and private notes. |
| Do I sleep differently after using my phone late? | `phone_use` returns time by day and app, unlocks, and use before and during measured sleep. Empty unless you turned it on. |
| How are my home measurements trending? | `blood_pressure`, `blood_sugar`, `body_weight` |

`compare_nights` groups complete O2Ring files by their local start time, from noon to the next noon. A night can have ring data alone. Each strict run below 90% includes a recording ID, a start offset, first minimum time and exclusive end. The recording list compares the device summary, in-range readings (50–100% regardless of movement or reminders), and the historical strict filter. The strict series excludes all seconds marked with movement or a reminder. Each recording reports how many low seconds each rule removes and any remaining difference from the ring. The phone’s Sleep permission includes ring summaries. Raw readings require separate permission.

On the phone open **Pulse oximeter → Recent O₂Ring S recordings** and tap a session. With Sleep access, pass its `recording_id` to `compare_nights` for the same read-only review. Follow `next_offset` with `offset` until null. Each review reads the saved file again, including recordings synced before this feature. The report groups consecutive in-range readings below 90%, including seconds with motion or reminders. Pulse medians cover the dip and up to 30 seconds on either side. Sleep stages, possible snoring and available CPAP signals use recorded clocks. Daily AHI cannot identify an individual event. Missing coverage stays unknown.

The optional raw reader returns the original oxygen and pulse bytes (including any sentinels), the original third byte, movement, reminder indicators and the strict exclusion reason. The OxyII layout was checked with generated samples across all 256 marker values using the Lepu 1.4.3 SDK. Movement occupies the low six bits, scaled by two. Bits 6 and 7 are pulse and oxygen reminders respectively. Neither a reminder nor agreement with the device summary establishes measurement accuracy.

`pulse_nights` and `pulse_trends` read the Mac’s generated summary index. Refresh the report if their results are stale. `sleep_and_recovery` reads separately imported sleep and recovery records. The optional [Health Connect to Webhook](https://github.com/mcnaveen/health-connect-webhook) integration uses `bodyreadout sleep-setup`. Keep the printed token private.

### Optional meal analysis

For a trusted vision agent, add `--meal-analysis` to the existing BodyReadout command. One connection then offers reporting plus five tools to list, claim, retrieve, save and release meals. The same connection supports both arrival and meal notifications. Agents can only submit a first estimate for an active claim. They cannot overwrite reviewed meals.

Meal analysis runs through the agent you choose. It can forward images to its provider. Check its processing and storage settings before enabling photo access. [Setup, permissions, queue and tool contract](pulse/BUILD.md#meal-analysis-through-mcp).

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
read_only_tools = ["live_workout", "training_summary", "list_workouts", "workout_minutes", "workout_recovery", "compare_nights", "pulse_nights", "pulse_trends", "sleep_and_recovery", "watch_recordings", "watch_minutes", "watch_raw", "ring_recordings", "ring_raw", "blood_pressure", "blood_sugar", "body_weight", "phone_use"]
```

</details>

## Privacy and storage

### Android

In phone-only mode, BodyReadout keeps the main history in private app storage. Use **Today → Phone server → Backups** to export a passphrase-protected copy of saved records, workouts, photos and unexpired audio. Device pairings and pending uploads stay on the phone. Back up your history before uninstalling the app.

Use **Phone server → Computer** to manage an optional computer link. Access for external AI assistants is a [separate permission](#share-from-an-android-phone).

### Computer

| Location on macOS | Contents |
| --- | --- |
| `~/Library/Application Support/BodyReadout/` | `workouts.db`, configuration, workout backups and optional integrations |
| `~/Library/Application Support/BodyReadout Health/` | Watch sessions, phone imports, optional audio, home measurements, reports and pairing credentials |

The watch retains unacknowledged batches. In companion mode, the phone can queue readings locally until the Mac confirms delivery. **Saved on Mac** confirms receipt. It does not imply that every local copy has been erased.

- **Backups** cover the workout database. BodyReadout keeps the newest 14 days of copies and the last copy of each month. Configure `backup_folder` on a separate private drive and back up the BodyReadout Health folder separately. A synced folder shares its contents with the configured storage provider.
- **Restore** with the tracker stopped. Preserve the existing database and its WAL and SHM files together outside the active folder. Decompress the selected backup as `workouts.db` and restart the tracker.
- **Exports** contain personal information. `bodyreadout export` prints workout and imported sleep data as JSON. **Export Sensor Data.command** creates sensor exports under BodyReadout Health. Keep these files outside the checkout.

## Repository and contributing

| Path | Responsibility |
| --- | --- |
| [src/bodyreadout](src/bodyreadout) | Workout recording, local web dashboard, home readings and MCP |
| [Device SDK](src/bodyreadout/device_sdk) | Bluetooth manifests, adapter generator and offline tests |
| [src/pulse_insights](src/pulse_insights) | Shared overnight and post-workout calculations |
| [pulse/night-phone](pulse/night-phone) | Android device connections, recording, local history, on-device analysis and sharing |
| [pulse/wear](pulse/wear) | Wear OS sensor recording and transfer to the phone or computer |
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
