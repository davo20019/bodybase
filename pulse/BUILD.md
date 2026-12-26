# Building the companion apps

Bodybase uses one Python environment at the repository root. The Mac dashboard and MCP server share the calculations in `src/pulse_insights`. The dashboard creates a private local summary index. The MCP tools only read existing reports and the local workout database. No AI provider is required.

## Mac

From the repository root on macOS, with Python 3.11 or newer, run

```sh
python3 -m venv .venv
.venv/bin/python -m pip install -e '.[ai,pulse]' pytest
.venv/bin/python -m pytest
cd pulse
../.venv/bin/python -B -m unittest discover
../.venv/bin/python -B morning.py
../.venv/bin/python -B review.py
```

The optional native launcher requires Xcode command-line tools. From `pulse`, run `bash desktop/build.sh` to install in your Applications folder. Run only one instance of each receiver. Preserve the existing Application Support folders when upgrading. Start the MCP server from the root with `.venv/bin/workout-tracker mcp`. Keep the client local and trusted. A remote model may receive tool results through its client.

## Android

Install JDK 17 and Android SDK 36. Obtain the Samsung Health Sensor SDK 1.4.1 and Health Data SDK 1.1.0 separately from Samsung under their own licenses. Set `BODYBASE_SENSOR_AAR` and `BODYBASE_DATA_AAR` to the absolute paths of the corresponding API AARs. Keep SDKs and signing keys outside the tree. Release builds here use local developer signing. Do not distribute these builds.

Choose a private folder outside Git for `BODYBASE_PHONE_ASSETS` (default `~/.bodybase/phone-assets`). Place exactly these two inputs in it for phone functionality.

* `mac.txt` contains the local receiver's LAN IPv4 address followed by a newline and the base64 DER **public** certificate from `wifi_receiver.credentials`. Never copy a private key or token. Pairing still requires a separate one-time code.
* `yamnet.tflite` is the YAMNet classifier linked in [Local software](README.md#local-software). The tested model has SHA-256 `10c95ea3eb9a7bb4cb8bddf6feb023250381008177ac162ce169694d05c317de`. Keep the original attribution and review the provider's distribution terms.

From `pulse`, run `./gradlew :wear:assembleRelease` and `./gradlew -p night-phone :app:assembleRelease`. If using the local installation helpers, copy the two release APKs to `pulse/WorkoutPulse.apk` and `pulse/PulseNight.apk` respectively. These APKs contain local configuration and must remain private.

## Privacy and interpretation

Keep logs, captures, exports, databases, credentials and recordings under your private application data folders. Do not use real readings as sample fixtures. Before a commit, run `.venv/bin/python tools/check_pulse_sources.py` from the repository root and inspect the staged diff. The check catches common accidental additions and cannot certify that arbitrary text is free of private information.

The nightly summary uses the longest Night recording on a wake date. It requires a final marker, all parts, at least two hours and sufficient pulse samples. Marked awake and off-wrist intervals are excluded from timing and movement. Missing values are never treated as zeros. Compare one data source at a time. Wrist pulse variability is separate from ECG-derived HRV. See the [systematic review on optical pulse variability and HRV](https://pmc.ncbi.nlm.nih.gov/articles/PMC13517957/).

Sleep interruptions count only awake stages surrounded by continuous labeled sleep. Movement uses well-sampled minutes with at least five moving seconds. Respiratory variability is the population SD of at least five observed rates per source. Optical swing and cycle period come from accepted quiet minutes. Oxygen frequency compares adjacent interval averages that fall by at least three percentage points, with no gap over 30 seconds. Rates require five pairs covering an hour. This cannot establish the number of brief oxygen events.

Recovery compares pulse, movement and variability with at least seven comparable prior nights over 30 days. It requires at least 80% pulse coverage, 30 source-matched timing minutes and movement coverage of at least half the session. It is an experimental descriptive percentile. No result is a diagnosis or a clinical or training recommendation.

Workout recovery uses the last movement and observed pulse around 60 and 120 seconds later. Keep the heart-rate source connected for 125 seconds after exercise. For live pulse, Bodybase briefly keeps the connection available and stores window medians locally. It leaves the workout end time unchanged. Pausing cancels follow-up. Historical sessions can use existing workout samples. Missing windows stay blank.
