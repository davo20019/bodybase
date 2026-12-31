# BodyReadout for watch, phone and overnight data

See the [monorepo build and setup guide](BUILD.md) before running the launchers.

## Gym equipment and sync

With Android 1.31 or later, open **Today → Start workout → Connect new device**. Allow Nearby devices and wake the machine. Pick a compatible Bluetooth FTMS indoor bike, treadmill, rower or elliptical. If the machine hides its type, try **Show other Bluetooth devices**. Some machines require their manufacturer's app. The phone subscribes only to workout data and cannot adjust the machine.

Choose **Just this workout**, **48 hours after each workout** (default) or **Always on this phone**. Remembered machines appear at the top of the gym screen. Tap one and press **Start workout** to reconnect. Only movement after Start is recorded. A completed workout renews the 48 hours. Expiry removes the shortcut when the app next checks it. You can also forget the machine immediately. A changed Bluetooth address requires a new scan.

Use **Finish workout** in the app or notification. The phone also finishes after two minutes of inactivity on a treadmill or one minute on other machines. It stops waiting after two minutes without initial movement and limits each recording to 12 hours. Gym heart rate comes from the selected machine when available. Automatic watch heart rate still applies to workouts recorded by your Mac.

The phone records privately even without Wi-Fi. It keeps normalized samples in a private journal and retries completed sessions using the existing paired Wi-Fi connection. On return home, the Mac phone receiver must be running. Android can delay background jobs. Open the device manager and tap **Sync now** to retry sooner. Your Mac stores the session in workout history. Retrying the same upload cannot create a second entry. Expiring a shortcut never deletes pending uploads or completed history.

For home devices, open **Settings → Connect new device**. **Add home equipment** scans near your paired Mac. Health accessories still use the existing phone setup screens. If you initiate accessory setup on your Mac, reopen the Android app on home Wi-Fi to confirm the request.

## Sharing sensor readings with assistants

On a phone running the built-in server, open **Settings → Phone server → AI clients → More options → Edit permissions**. Enable **Chest ECG and Bluetooth RR intervals** to share these recordings with the assistants enabled on your trusted Mac. Existing pairings keep their previous permissions until you edit them. Reconnect an assistant that caches its tool list. Turn off the same permission to revoke the readers.

- Open **Settings → Devices → Health → Chest ECG** to start a manual Polar H10 session or opt into recording on skin contact. You can review and delete recordings here. Automatic recording can run outside workouts.
- A selected Bluetooth workout heart rate sensor can also send RR intervals. The phone saves them separately during workouts. Some sensors send only pulse in beats per minute. A simultaneous chest recording and workout can contain the same intervals. Use one recording for each period.
- Call `sensor_recordings` to find IDs, sampling rates, gap counts, available signals and recording status. An unfinished recording may still be open or may have been interrupted. Older recordings contain only the ECG waveform.
- Call `sensor_ecg` for signed microvolts or `sensor_rr` for measured beat intervals in milliseconds and original Bluetooth ticks. Follow `next_offset` until it is null. Keep segments separate. Packet receipt times are approximate and can be shared by multiple beats. These experimental readings cannot diagnose a rhythm problem.

### Connecting another model

Start with the [Device SDK](../CONTRIBUTING.md#device-sdk) to search supported models and simulate an Android adapter. The registry supplies Bluetooth endpoints for both reusable notification profiles and specialized drivers. Each specialized driver still handles its own device protocol.

MCP readers are grouped by measurement in `night-phone/app/src/main/python/device_profiles.py`. A compatible device uses the same readers and permissions as others in its category. MCP tool metadata includes `bodyreadout/measurement` for discovery. This identifies the supported data type, even when the device is disconnected or its history is empty.

| Data | Adapter entry point |
| --- | --- |
| Workout machines | Bluetooth FTMS in `FitnessData`, then `GymLog` and the portable workout journal |
| Heart rate and RR | Bluetooth Heart Rate Measurement in `FitnessData.heartRate` and `FitnessData.rrTicks` |
| Chest ECG | Implement `EcgSource` and pass signed microvolt frames, sampling rate and gaps to `EcgRecording` |
| Oxygen and pulse | Standard Bluetooth PLX for live measurements. Completed O2Ring recordings use a separate format |
| Weight, cuff, glucose | Phone host adapters call `DeviceReadings.save` with a measurement profile, Unix milliseconds and normalized fields |
| Watch and sleep | Use the watch recording and sleep import formats. Keep contact, accuracy and timing information |

For example, an Android scale adapter can submit a confirmed weigh-in on a worker thread using `DeviceReadings.save(context, "weight", atMs, new JSONObject().put("kg", kg))`. The `pressure` profile takes integer `systolic` and `diastolic` in mmHg, `pulse` in bpm and a boolean `irregular` flag. Use `JSONObject.NULL` for an unavailable pulse or flag. The `glucose` profile takes integer `mg_dl` and a `when` value of `fasting`, `before_meal`, `after_meal`, `bedtime` or `JSONObject.NULL`. These observations stay in phone history and use the existing reports. The API does not enable remote writes.

A proprietary transport still needs a decoder. Keep device identifiers out of measurement data and test adapters with generated packets. For a new signal, register a profile with a validated storage format, bounded readers and an appropriate permission. Check both a fresh grant and a saved grant. Never expand a saved grant silently.

## Automatic workout heart rate

Use BodyReadout for Android 1.23 or newer on the Pixel and BodyReadout for Wear OS 2.7.0 or newer on the watch. Pair both with the same Mac first. Open the updated Pixel app once and check **Settings → Workouts → Automatic heart rate**. The paired Pixel listens on home Wi-Fi with a quiet Android service notification. Allow notifications to receive the single alert if sharing cannot start.

Keep the watch on your wrist with heart rate access and more than 15% battery. Start a workout normally. The Mac reads the loopback BodyReadout state every three seconds. A signed request goes through the Pixel using the paired watch connection. The watch sends heart rate directly to the authenticated Wi-Fi receiver without starting Bluetooth heart rate advertising. The relay uses no audio or location. Existing sessions, including Night, take priority.

The Mac atomically replaces the private file `~/Library/Application Support/BodyReadout Health/live-pulse.json` for each fresh reading. Its `kind` is `live-pulse-v1`, `at` is the sensor measurement time in Unix milliseconds and `bpm` is an integer. The file retains the latest measurement. Consumers should ignore stale timestamps. No workout pulse history is accumulated here.

The Mac allows about two minutes after the last live state for recovery. If the Pixel disconnects, the watch can also receive the stop indication on its own Wi-Fi link. Without receiver acknowledgments the watch ends automatic sharing after five minutes. You can stop earlier from the watch notification. The Pixel switch disables future requests. The receiver only reads workout state and never controls exercise equipment.

## BodyReadout Dashboard for Mac

Open **BodyReadout** from Applications or Spotlight and choose **Dashboard** in the menu bar. **AI Assistants** connects a phone to local MCP clients. The app runs the private dashboard in a Mac window. Closing the last window ends its local viewer. The watch and Pixel receivers run separately. **Morning Report.command** and **Review Nights.command** open the same dashboard in a browser. Keep Terminal open when using either command.

- **Overview** opens the latest eligible night. The date picker uses your wake date. Use **View → Latest night** in the app to return to the newest report.
- **Timeline** lets you select a minute, zoom and play available clips beside the matching pulse and oxygen data. An interval does not give the precise time of its low. Audio is available only when saved and unexpired.
- **Trends** displays the longest eligible Night per wake date. Select a metric or compare weekly and monthly medians. Weeks start Monday. The chart shows up to twelve populated periods and the table includes all periods. Missing values stay blank. The personal baseline uses a separate quality filter.
- **Data quality** lists missing files, signal gaps, battery and health imports. Use **Mark time awake** to correct a completed night without changing the original samples.
- **Recordings** includes short sessions, research recordings, saved audio and the complete oxygen archive. **Journal** stores notes locally. **Devices** shows Mac background process status and last file times. A running process alone cannot confirm that a device is connected or recording.

BodyReadout includes the runtime and viewer resources. To rebuild the single Mac app from source, run `./desktop/build.sh` in this directory. The build checks the WebKit window before replacing the app. Previews under `desktop/preview` use synthetic data.

## ResMed Air11 on the Pixel

Experimental, direct Bluetooth. Open **Settings → CPAP machine → Look for my machine** with the machine idle and the Pixel nearby. Grant Nearby devices if requested. Scanning lasts 15 seconds and also checks devices already connected or paired on this Pixel. A candidate is not a verified data link. Leave myAir paired for this check.

**Pairing can displace the existing myAir Bluetooth connection.** Only choose **Pair & check** on your own compatible Air11 if you accept that risk. Follow the machine's pairing prompts, and enter its displayed code only in BodyReadout. No myAir login is involved. The first connection is a 60-second live check. If it fails, note the stage shown. Do not send a code, unpair myAir, reset the device or change therapy to troubleshoot. Forgetting in BodyReadout clears only the local pairing.

After a check with usable samples, **Record live session** starts a user-controlled recording with a persistent notification. **Stop recording** ends collection only. The connection also ends on disconnect, prolonged silence or after 12 hours. This cannot retrieve past nights or fill gaps. Do not depend on this experimental feature for monitoring or treatment. It does not control therapy, change pressure or update firmware.

The phone queues blocks privately and retries over the paired Mac connection. Open **Journal → CPAP** in the Mac viewer to check recent uploads. A packet count does not establish mask use, sleep, apnea events or machine AHI. Test captures are labeled separately and do not fill the journal. Keep your normal therapy and monitoring independent of the app.

## Bluetooth pulse oximeters

Open **Settings → Your devices → Pulse oximeter** in BodyReadout for Android. Wake your oximeter, tap **View live readings**, allow **Nearby devices** and select your device. No vendor app or account is required. BodyReadout remembers one oximeter. **Forget device** lets you choose another and keeps saved recordings. Manual live viewing ends when you disconnect or leave the screen.

| Device or Bluetooth service | Live readings | Completed recordings |
| --- | --- | --- |
| Devices advertising the [Bluetooth Pulse Oximeter Service](https://www.bluetooth.com/wp-content/uploads/Files/Specification/HTML/PLXS_v1.0.1/out/en/index-en.html) (PLX, 0x1822) | Continuous notifications or spot-check indications | Live display only |
| Wellue O2Ring S (T8520, [OxyII protocol](https://github.com/nglessner/o2ring-s-protocol)) | Oxygen, pulse and battery | Tap **Sync O2Ring S recordings** |

**O2Ring S** · Connect once before the first recording to set the ring clock to the phone’s local time. The ring may appear as **S8-AW** or **T8520**. After wearing it, take it off, wait for the countdown to finish and wake it with the touch button. Tap **Sync O2Ring S recordings** and keep the screen open. If the sync service is unavailable while worn, retry with the ring off. Sync leaves the original recordings on the device. A repeat download with the same start time and contents is safe. A different recording with the same start time cannot overwrite an existing one.

In phone-only mode, choose **Enable automatic sync** after connecting and disconnecting your O2Ring S once. BodyReadout watches for the saved ring over Bluetooth, including with the screen off. Open **Pulse oximeter** or tap the notification for live oxygen, pulse and battery. Automatic sync uses extra battery and can keep other apps from connecting to the ring.

**Ring readings by hour** shows O2Ring S readings saved on the phone while you wear it. Automatic sync continues in the background. Manual viewing saves readings while the screen is open. Check **Last saved** for the latest successful write. The hourly view refreshes about every 30 seconds while readings arrive. Use **Choose date** to see earlier days. No chat or network connection is required.

Each valid Bluetooth sample uses the phone’s receipt time. BodyReadout updates a private five-minute snapshot on each write and includes these snapshots in phone history backups. After sync, the hourly view automatically fills gaps from the completed O2Ring S recording. For each second, phone readings take priority for oxygen and pulse separately. Each observed second has equal weight in the hourly averages. **From ring file** counts seconds supplied entirely by the recording. **Partially filled** counts seconds where the phone received one of the two measurements and the recording supplied the other.

The ring file uses its own local clock, which may differ from the phone’s. The view skips files with ambiguous local start times and omits invalid or conflicting file values. Missing readings stay unknown. Both originals are preserved. Night reports still use completed recordings. Live sharing keeps its existing two-minute limit.

In phone-only mode, **Phone server → Sharing → Edit permissions → Live oximeter** allows assistants on the trusted Mac to call `live_oximeter`. You can also choose it for a temporary session. Live viewing and automatic sync use the same Bluetooth connection as the phone display. Reading the tool never starts a connection. The phone keeps up to 120 samples from the last two minutes in memory. The tool returns the latest 30 by default. Use `limit=0` for just the current snapshot. Timestamps are phone receipt times in Unix milliseconds. The phone checks freshness with its elapsed clock. It returns missing values as null and stops reporting current values after 12 seconds without a sample, on lost ring contact or at disconnect. Standard PLX contact is unknown.

After removal, keep the ring near the phone through the countdown. BodyReadout checks for finished files and retries interrupted transfers. If the ring switches off too soon, wake it with the button. **Turn off automatic sync** releases the connection and restores manual controls. **Forget device** also turns off automatic sync. Both leave previous recordings intact.

In phone-only mode, **Recent O2Ring S recordings** shows up to seven recordings from private phone storage. A watch is optional. Averages exclude invalid samples. Coverage is the share of seconds with usable oxygen. Companion mode sends recordings to the paired computer over home Wi-Fi and requires a receiver with ring support. Both modes use the [same reader](../src/bodyreadout/ring.py) and preserve the ring’s original local timestamps. Night comparisons keep ring readings separate from the watch.

Support is experimental and depends on the services and formats the device exposes. Encrypted O2Ring S firmware requires a [build with the Viatom SDK](BUILD.md#o2ring-s-firmware-support). The original O2Ring uses a different protocol. The OxyII MIT notice is bundled under `assets/notices`.

## Guest Mode on the Pixel

In BodyReadout 1.34, open **Today → Guest Mode → Start Guest Mode** before sharing the cuff or scale. Wait for the cuff to finish and the scale display to turn off, then tap **Guest Mode → End Guest Mode**. Both devices stay in Guest Mode across restarts until you end it. Pairing, manual pauses, other devices and readings already queued for delivery are unchanged.

The phone ignores incoming cuff and scale readings during Guest Mode. It keeps the session boundaries privately on this phone so it can also exclude delayed cuff readings by measurement time. Check the cuff clock before sharing. An incorrect timestamp can put a reading outside its session. The scale sends no measurement time, so after the first guest session every new weigh-in needs confirmation before it can enter history or sync. Tap **Not me** for a delayed guest weigh-in.

## RENPHO ES-CS20M on the Pixel

Open **Settings → Scale → Find scale**. Allow Nearby devices and notifications. Close the manufacturer's app, wake the scale with a foot tap, select the matching QN or RENPHO device and choose the unit already displayed. If you change units later, pause and repeat setup. BodyReadout remembers one Bluetooth address. A filtered foreground scan resumes after a restart. Leave Bluetooth on and keep the phone nearby. Once the scale goes dark, step on it and wait for the final result.

Confirm the first reading under **Weight**. BodyReadout compares subsequent readings with the most recently received confirmed weight, in either direction.

| Difference | What happens |
| --- | --- |
| Up to and including 3 kg | Saves automatically unless the scale has been shared in Guest Mode. |
| Over 3 kg through 10 kg | Asks **Is this you?** before saving. |
| Over 10 kg | Stays privately under **Weight → Review unusual readings** without an alert or a home screen prompt. |

Guest Mode excludes live guest readings. After sharing, close matches also need confirmation. Unconfirmed readings stay in the phone’s private inbox, outside history, backups and sync. **Yes, save** accepts one reading, **Not me** discards it, and **Later** leaves it in place. Upgrading moves existing pending changes over 10 kg to silent review when there is a confirmed comparison weight. Times on this screen are phone receipt times. Live weight packets do not carry a measurement time.

The [QN protocol reference](https://github.com/ronnnnnnnnnnnnn/renpho-escs20m) lists FCC ID 2A26P-ESCS20M. The MIT notice is in the APK under `assets/notices`. The client subscribes to FFF1 in FFF0, replies via FFF2 only when requested (display unit and timestamp for initiation, plus the transient weight-only guest reply for extended devices). It never queries offline records, modifies stored profiles or updates firmware. Basic final status 1 and extended final status 2 carry hundredths of a kilogram, independent of the scale display. With **Include body composition data** enabled, the phone retains the original final message for accepted readings. In phone-host mode the optional desktop copy sends weight only, without the raw frame. Optional standard reads request the battery level and firmware version. The battery value may be stale. A session accepts one final result and ignores identical retransmissions within 15 seconds.

The Pixel records Unix milliseconds at final receipt, keeps confirmed uploads privately and retries over Wi-Fi using the existing authenticated Mac connection. The receiver validates the exact weight-v1 fields and publishes `~/Library/Application Support/BodyReadout Health/weight/<at>.json` atomically before acknowledging. A lost acknowledgment can be replayed safely. A conflicting file never gets overwritten.

### Body composition

For raw scale uploads from the companion build, the receiver independently checks the final frame type, length, checksum, status and weight. It writes the original weight-v1 file and a private `scale/<at>.json` containing the raw message. Both must be durable before an acknowledgment. Unconfirmed results stay in the Pixel inbox. Turning off raw uploads affects future measurements. This option does not prevent the scale from passing current. Check [RENPHO safety guidance](https://renpho.com/pages/user-manual-body-composition-scale) before using the electrodes.

On a phone hosting its own history, open **Today → Dashboard** and select **Body composition** from the **Section** menu. On the Mac, open **Dashboard → Body composition**. Choose **Set up estimates** to save height, date of birth, sex and the athlete option in a private profile on that device. The profile is included in full history transfers. It is never sent to the scale.

If you previously entered your age, choose **Edit details** to add your date of birth. Until then, the original approximate ages still apply. BodyReadout calculates age in completed years on each weigh-in’s local date. For February 29 birthdays, age advances on March 1 in other years. Editing or removing your details leaves the original measurements intact.

Weight-only records can show BMI. Other estimates require an age of 18–120 at the time of the reading and usable resistance data. Missing or known encoded impedance never triggers a body composition estimate. The first usable resistance field supplies the standard formula. Athlete mode uses the reference athlete regression without a resistance term.

The QN 0x04 approximation and related estimates use [renpho-escs20m](https://github.com/ronnnnnnnnnnnnn/renpho-escs20m) under the MIT license in `third_party/renpho/LICENSE`. Use these estimates for personal comparison under consistent conditions. They can differ from proprietary app results. There are no estimates for metabolic age, visceral fat or subcutaneous fat from these fields. Select a metric and a 7, 30, 90 or 365 day range to see available data.

The phone keeps only the newest blood sugar, blood pressure and weight, for its Today screen. When you open it on home Wi-Fi, it asks the paired Mac for them. That screen is hidden from screenshots and the recent apps list.

## Blood sugar history on the phone

Tap **Blood sugar** on Today. The paired Mac sends the last 90 days, and the phone keeps that copy in its private storage to show away from home. Fasting, before-meal, after-meal and bedtime readings are compared only with their own kind. A usual range needs eight readings and covers the middle eight in ten. It is what is usual for you, not a medical target. The Mac works this out with plain arithmetic, no AI.

## Phone use

Off by default. In BodyReadout for Android, open **Settings → Phone use → Turn on** and allow usage access. The phone reads Android's own record of which apps were open and sends it to the paired Mac about every four hours on Wi-Fi. It never reads what is on the screen. Android keeps about a week, so the first delivery includes recent days.

The Mac keeps one file per day under `BodyReadout Health/phone-use/`, without application-level encryption. The dashboard shows it under **Phone use**, next to sleep times already imported from Samsung Health. App names are personal: a connected AI can read them with `phone_use`. Tap an app on the phone to hide it. Its time still counts, and its name is removed from the phone and from past days on the Mac. Turning this off offers to delete every day on the Mac.

Totals can differ from Digital Wellbeing. The home screen is not counted.

## Meal photos

In BodyReadout for Android 1.26, open **Today → Log a meal**. Add up to four photos of one meal: the food first, then any nutrition labels. You can also share one image to BodyReadout. Describe ingredients, amounts and leftovers in the notes, or tap **Speak** and say them. Speech becomes text on the phone. The audio is not saved or sent, and there is no cloud fallback.

For something you have often, photograph its label once and tap **Keep as a usual food**. **Add a usual food** then puts that label and one serving in the notes of any meal. Usual foods stay on the phone until added to a meal. Set the local time of the first bite, check the preview and tap **Save meal**. The phone re-encodes each photo up to 1600 pixels without location metadata. The original in your gallery stays where it is. An app-private queue retries on Wi-Fi. “Saved on Mac” confirms receipt only.

The paired receiver saves each entry under `BodyReadout Health/meals/<uuid>/` in Application Support. **Notes written in 1.26 or later are shared with the meal agent you connect, along with the photos.** Its provider may be a cloud service. Notes from older versions stay private. The resized photos, first bite time and notes stay separate from the model output and your edits. Photos remain there until you remove them. These are user-private files with no application-level disk encryption. Use FileVault and protect backups. The receiver stores photos without running inference. A saved photo waits for an optional [meal analysis agent](BUILD.md#meal-analysis-through-mcp).

Open **Meals** on the Mac. Review food names, ingredients, portions and total calories, carbohydrate, fat, protein and fiber estimates. The confidence label is the model's own assessment of food identification. A picture cannot establish how much you ate. Check portions, hidden ingredients and leftovers. Do not use estimates for medical decisions. You can enter corrections even when analysis is unavailable. Saving a manual entry removes that meal from the pending queue. The dashboard shows the source of new agent estimates.

Glucose matches use measurement times, independent of upload order. Windows run from 30 minutes before through first bite, then 105–135 minutes after. In each window, explicit meal marks take priority, then proximity to first bite or two hours. Unmarked checks appear as tentative only when unambiguous. Fasting and bedtime tags are excluded. No reading is reused across meals. Deltas require both checks. These associations cannot establish that food caused a change.

MCP clients can call `meal_glucose` to read recent estimates or reviewed entries with matching glucose. It omits photos, paths, notes and record IDs. Food labels and glucose are personal data. A connected client can forward results to its model provider. Glucose matching and manual review work with no agent connected.

## Accu-Chek Guide on the Pixel

In BodyReadout for Android 1.9, pair the Guide once in Android Bluetooth settings using the PIN displayed on the meter. Check that your meter and Pixel show the same local time. Open **Settings → Blood sugar meter → Choose my meter**, allow Nearby devices and notifications and select your meter. The ongoing notification indicates the listener is enabled. Keep Bluetooth on and the Pixel nearby during tests. Pause automatic import on the same screen.

First sync imports available history. Later connections request only sequence numbers after the last complete batch for that bond. The Pixel commits the inbox and cursor together. Incomplete transfers retry from the previous cursor. It uses the [Bluetooth Glucose Service](https://www.bluetooth.com/wp-content/uploads/Files/Specification/HTML/GLS_v1.0.1/out/en/index-en.html) and enables notifications for measurements and context plus indications for record access. The only characteristic write is Report Stored Records. No clock setting or deletion. The timestamp combines the meter base time and signed minute offset in the phone’s local time zone. The meter supplies no geographic time zone. Control tests, failed results and invalid timestamps are excluded.

Unmarked tests sync with `when` set to null. Expand the private notification to choose one of the four timings, or tap **Add timing** on the Guide screen. The notification shows the newest outstanding test. Dismissal leaves it in the inbox. The phone retries on Wi-Fi and shows **Saved on Mac** only after acknowledgment. A late answer updates the original file in `~/Library/Application Support/BodyReadout Health/glucose/`. A stale unmarked upload cannot clear an answer. Manual and meter entries cannot overwrite each other.

Protocol reference for the Guide and automatic import is [flutter_roche_accu_chek_ble](https://github.com/qazwsx855193/flutter_roche_accu_chek_ble). Its MIT notice is bundled in the APK under `assets/notices`.

## Pixel manual blood sugar

In BodyReadout for Android 1.8 or later, open **Today → Type a blood sugar**. Enter a whole number from 10 to 600 mg/dL. Pick Fasting, Before eating, After eating, Bedtime or Not sure. The time defaults to now. Tap the date or time to change it. Select **Review reading**, check the number, timing and measurement time, then choose **Edit** or **Save reading**.

The Pixel saves the entry privately and retries over Wi-Fi if the paired Mac is offline. **Saved on Mac** appears only after the receiver confirms that entry. **Retry Mac sync** starts another attempt. The Mac writes a temporary file and renames it to `~/Library/Application Support/BodyReadout Health/glucose/<at>.json` using the measurement time in Unix milliseconds. A repeated delivery of the same entry is safe. A different entry with the same timestamp stays queued to protect the existing file.

## Pixel blood pressure cuff · A&D UA-651BLE

In phone-only mode open **Today → Blood pressure → Ring comparison**. BodyReadout shows the latest individual cuff reading with an irregular pulse flag, including its time, pressure and pulse. Use **Older flag** or **Newer flag** to review other alerts. Guest Mode hides the panel. A missing or negative flag never triggers a comparison.

Each row covers one minute. **Near cuff time** spans 30 seconds before to 30 seconds after the stored cuff time. **Before** and **After** are the adjacent minutes. The cuff sends one timestamp, so the exact measurement interval and individual beat times are unknown. The panel updates as the later readings arrive. It also works with previously saved readings and delayed syncs.

For each metric, BodyReadout averages the phone’s valid Bluetooth samples within each second, then gives each observed second equal weight. A completed ring file can supply missing seconds. Ranges use the underlying readings. Coverage shows how many of the 60 seconds had data. Device clocks can differ. This comparison cannot confirm or rule out an arrhythmia.

Install BodyReadout for Android 1.7 or later on the Pixel while night listening is stopped. Keep the existing Mac pairing. In **Settings → Blood pressure cuff**, hold START on the nearby cuff until **Pr** appears, release and tap **Find cuff**. Grant Nearby devices. Pick your monitor, tap **Pair and listen** and approve the Android pairing request. The cuff should display **End**. A name may be absent. If multiple devices appear, confirm the correct cuff before selecting. The app performs no cuff writes until Android confirms the bond.

Keep Bluetooth on and the Pixel nearby when measuring. The listener runs independently of night listening and automatic health sync. The selected bond is saved for reconnection. Use **Pause cuff listener** to turn off collection or **Resume paired cuff** to re-enable it. If Android force-stops the app, reopen BodyReadout. After changing batteries or time zones, reconnect to sync the clock before measuring. On the setup screen, check that the cuff clock sync was confirmed. A failed measurement or unusable timestamp is skipped.

The background service uses a filtered Android BLE scan for the selected address. On each connection, the only remote writes are setting Date Time (0x2A08) when supported and enabling the Blood Pressure Measurement (0x2A35) CCCD under service 0x1810. The listener accepts repeated indications until disconnect or 30 seconds of inactivity. The cuff controls the backlog and can retain up to 30 unsent measurements. Data already transferred to another collector may no longer be available.

A reading uses the cuff's local calendar fields with its last synced time zone, or the Pixel zone on initial pairing. The standard includes no UTC offset. Missing timestamps, invalid dates, ambiguous or nonexistent daylight-saving times and times over two minutes ahead of the Pixel cannot be reliably dated. A plausible but incorrect device clock cannot be detected. Pulse and irregular-pulse status stay null when absent. Motion or fit warnings alone do not establish a failed measurement. The app converts kPa to mmHg before rounding.

The Pixel writes each reading to private, backup-excluded storage. An authenticated TLS upload to the paired Mac requires Wi-Fi and an acknowledgment for each reading. Offline retries use a short backoff and a persisted Android job. The Mac atomically saves **~/Library/Application Support/BodyReadout Health/pressure/&lt;at&gt;.json** with owner-only permissions. Repeated identical deliveries are acknowledged. Conflicting results at the same timestamp stay on the phone for review and do not overwrite the original. The cuff screen shows queued delivery status without putting values in notifications or public logs.

References include the [A&D manual](https://medical.andonline.com/wp-content/uploads/2022/08/UA-651BLE-Manual-1WMPD4004526C.pdf), [Bluetooth Blood Pressure Service](https://www.bluetooth.com/wp-content/uploads/Files/Specification/HTML/BLS_v1.1.1/out/en/index-en.html) and [GHzJeff's pairing and transfer notes](https://github.com/GHzJeff/ha-ad-bp-ble). This implementation was written independently using the documented behavior.

## All-day heart rate with the phone server

On the watch, open **BodyReadout → All-day pulse → Turn on**. Allow heart rate and background access on the watch. This foreground service uses the Wear OS heart rate sensor independently of Samsung Health, Health Connect, Night and workouts. It keeps one valid pulse sample per minute when available. It pauses while charging or at 15% battery and attempts to resume after a restart. Check watch settings if Wear OS stops the service. Continuous sensor use can shorten battery life.

Open **Today → All-day heart rate** on the paired BodyReadout phone server. With **Receive watch data** on, the watch tries to send recent minutes over the existing authenticated Wi-Fi link about every 15 minutes while collecting. Offline samples remain on the watch. **Sync now** on the watch retries the transfer. Use **Refresh** on the phone to reload the local copy. Each device keeps the most recent 1,440 minute slots, pruned on read or write. An hour bar counts minutes with samples, including the current partial minute. The latest pulse and range refer to these samples only. A gap can include delayed sync, charging or missing wrist contact.

**Turn on reminders** optionally adds half-hourly phone checks. After two hours without a recent sample, one reminder appears until fresh data arrives. Scheduling is approximate. No ECG or medical alerts are provided. This feature does not send readings to the Mac or assistants.

## Direct watch measurements · BodyReadout for Wear OS 2.5

For a spot check outside a recording, use **BodyReadout on the watch → Record → Blood oxygen → Measure**. Allow oxygen access on the watch. Wear the watch snugly about a finger above your wrist bone, with your forearm supported near heart level. Keep still and quiet for up to 30 seconds. Leaving the screen cancels measurement. If the sensor times out or reports movement or weak contact, no value is saved. See [Samsung’s guide](https://developer.samsung.com/health/sensor/guide/measurement-guide.html).

Only a fresh, completed Samsung result is stored. The watch keeps it until the paired Mac acknowledges the encrypted transfer. **Retry sync** or **Sync saved data** can resend queued files. Open **Recordings → All oxygen readings** and choose **Watch · Spot check**. These events have their own timestamps and source in oxygen.csv. Daytime measurements stay outside the overnight chart. A spot check works without a Pixel. Overnight oxygen still depends on readings from Samsung Health through the Pixel.

**More sensors** starts one optional foreground test at a time. Heart rate with beat intervals, optical green/red/infrared and skin temperature run for up to 60 seconds each. For an ECG waveform, rest a finger lightly on the upper Home button once the watch asks for contact. Open the corresponding research recording in Review Nights to inspect the raw samples, status fields and channel plots. These tests leave Night mode unchanged. No waveform is used to diagnose a condition or estimate oxygen.

This private build requires [Samsung Health Sensor SDK 1.4.1](https://developer.samsung.com/health/sensor/overview.html) and [Health Sensor Service developer mode](https://developer.samsung.com/health/sensor/guide/developer-mode.html) on the watch. Place the separately licensed library in `wear/libs/samsung-health-sensor-api-1.4.1.aar`. Keep the AAR and private APK out of the public repository. Distribution requires Samsung approval.

## When the watch has sleep data but oxygen is missing

Keep the devices close and check that Galaxy Wearable shows a local connection. If Samsung Health on the watch says to connect to the phone, open Samsung Health on the Pixel and refresh Home. Check the Sleep detail for the correct wake date. Opening BodyReadout on home Wi-Fi starts another Health Connect check when automatic sync is enabled. The automatic check also runs on its own schedule. The Mac records when it received each result, including empty results. An empty result only describes what Samsung Health shared through Health Connect.

The report keeps watch sleep averages separate from individual samples. A watch average transcribed into a local sleep observation is labeled with its source. When the only Health Connect oxygen record in a continuous run of sleep stages lasting at least 10 minutes is stamped at its exact start, the report labels it a possible summary. These values remain in the oxygen archive and oxygen.csv, with the interpretation column identifying them. They do not contribute to minute plots or sound comparisons. Later records cause the report to reassess the block.

## Smart Night · watch 2.6.8 and Pixel 1.16

Open **BodyReadout on the watch → Sleep settings → Turn on every night** once and allow temperature, background health access and alarms if prompted. Check for **On every night**. Alerts are optional. Enabling the schedule selects direct wrist temperature and beat intervals. Disabling the schedule stops future automatic starts. Open setup outside a recording to review permissions.

**Left-side cues on Galaxy Watch** use the accelerometer already running during a sleep recording. Go to **Sleep settings → Left-side cues**. Teach left, back and right. Stomach is optional. For each pose, tap **Start**, settle into bed within 12 seconds and keep your arm still for 5 seconds. A tap marks the end. Select a saved side and **Add pose** for other natural arm positions, up to four per side. Tap a numbered pose to replace or remove it. The watch rejects duplicates and positions that look too similar across sides. Recalibrate if you switch wrists or change the watch orientation.

**Check a pose** compares a fresh reading against the side you choose without saving it as a reference. The check count resets when you edit the poses. A 0–100 match score combines the closest arm angle, separation from other sides and steadiness. It is a similarity score, not a probability. Weak matches below 75 and uncertain windows stay quiet.

**Silent learning** starts when you first complete calibration. Existing users keep their saved poses and prior on/off setting. Select **Learn silently** to try the detector without overnight vibration. Review **Last recording** for time estimates, likely turns, unconfirmed changes, and the time, pose and score of each simulated cue. No poses are learned automatically. Choose **Enable cues** to receive taps or **Turn off** to stop tracking. **Test gentle buzz** previews the vibration.

A likely turn needs a stable starting position, sustained movement with changes in acceleration, and a distinct stable destination. A stationary starting pose alone does not trigger cues. Each non-left match must persist for 3 minutes after the movement. The first 10 minutes are quiet. Requests are at least 15 minutes apart with a maximum of 4 per recording. Tap the cue line during recording to pause or resume. Watch settings may silence vibrations.

Wrist angles cannot confirm torso position or sleep. A slow turn may be missed and arm movement can still resemble a turn. Check results while awake before relying on cues. References, pose check counts and the latest report stay on the watch. **Reset poses** removes these settings and estimates.

* The watch checks every 15 minutes starting at 10 PM local time. Two quiet, dark (≤10 lux) on-wrist checks 10–20 minutes apart can start a recording. Each check lasts eight seconds. The watch discards these samples. Reading quietly can look like bedtime.
* At 11 PM the watch starts even if light or movement is inconclusive. It skips known off-wrist time, charging, low battery (≤15%), active sessions and unavailable permissions. It retries until 6 AM. A regular Night recording started manually or from the Pixel in this window, or already running when the bedtime check fires, gets the same morning stop rules. Daytime tests and optical trials are excluded. A manual stop during the window prevents another scheduled start that night.
* From 6 AM, eight active minutes out of ten including the two most recent minutes can end a Smart Night session. Activity requires motion in at least 15 seconds of a well-sampled minute. Smart Night sessions end by noon or on charging. A low battery can end any session sooner. The watch stores readings locally between uploads. Keep the paired receiver available.
* **Pixel → Settings → Notice when I’m up** is enabled by default in this build. Between 6 and 9 AM, six uninterrupted minutes with the display on and unlocked can trigger one signed wake hint via the paired Mac on home Wi-Fi and the phone’s Wear OS connection. Locking the screen or a long monitoring gap resets the timer. No app names, screen content or screen history are sent or saved. The hint lasts two minutes. The watch requires recent accelerometer samples and movement in two distinct seconds over the previous ten minutes. This can miss completely still reading or mistake an unlocked screen and restless movement for waking. Android can delay the background check. The watch still uses movement and its noon cutoff independently if the phone or Mac is unavailable.
* Smart Night never starts or stops Pixel listening. Leave **Sleep → Record with my watch** off for independent phone listening. For Samsung imports, check **Settings → Bring in new nights** on the Pixel and select desired sources under **Health data → Other readings**. Keep Sleep stages enabled if you want to exclude marked awake intervals. Approve read access once. Check the Mac morning report for usable coverage and battery loss per hour after the first night.

## Two-minute breathing check · watch 2.6.3

1. Sit with your forearm supported and the watch face visible. Open **BodyReadout on the watch → Sleep settings → Breathing check → Start**. Allow optical access if needed. The green PPG sensor starts immediately, with ten seconds to settle before counting.
2. Breathe normally and count each chest rise in **Minute 1**. Start a fresh count when **Minute 2** appears. Avoid moving the wrist or touching the screen. The countdown stays visible while the app is foregrounded. The session stops automatically and syncs to your Mac.
3. In **BodyReadout → Dashboard → Recordings**, select **Breathing check → Compare breath counts**. Enter each count, leave missed minutes empty, then select **Save counts**. Counts are stored locally in `benchmarks/<session>.breaths.json`. The Mac subtracts your count from its estimate for the same 60 seconds. Intervals with movement or insufficient signal include an explanation in place of a number.

This checks a resting estimate. A successful comparison while awake does not establish overnight accuracy. The check is independent of battery testing and Smart Night, keeps overnight PPG off and never starts the microphone.

## Watch battery behavior in 2.8.12

In **Sleep settings → Battery report**, the watch shows the most recent session’s battery change, unusual drain, bulk Wi-Fi request time, failed attempts, deferred uploads and stop status. The estimate uses the average Wi-Fi request duration per upload window. It cannot tell how much charge the watch saved. If the watch loses power, the report reflects its last saved checkpoint.

Night uses the existing minute samples to estimate the time left before the 15% reserve. It checks a rolling half hour and switches bulk uploads to hourly when drain reaches about 10 percentage points per hour or the reserve is projected to arrive before the end of the window. After two upload windows without progress it waits two hours. At 30% or below, it saves locally. Low storage can trigger an earlier upload. The watch still tries a final sync on stop when power permits and requests another chance to transfer any backlog on the charger. These decisions do not change sensor rates or phone listening renewals.

Sessions keep their partial wake lock across link dropouts. The one-second signal and coverage cadence, sensor settings and battery diagnostics are unchanged. Battery and power changes trigger fresh guard readings on the next tick. The watch also checks every 30 seconds, or every second near the 15% stop threshold or when capacity is unknown. The idle menu redraws on changes. Night normally requests Wi-Fi every 30 minutes and at the end, starts uploading when available, and releases its request after the receiver acknowledges the queue. Disconnection discards only the in-memory transfer list. Unconfirmed files remain on the watch for retry.

For Night batches, the watch combines writes while preserving the six-file limit and separate acknowledgments. During recording, the watch releases the upload request on network loss, receiver failure or 25 seconds on Wi-Fi without a file acknowledgment. Each acknowledgment restarts the timer. The first two attempts allow 15 seconds to join Wi-Fi. Retries are scheduled around 40 and 99 seconds after the initial request within the two-minute window. The final attempt gets the remaining time. The separate phone sleep signal allows 12 seconds to join and 15 seconds to exchange a message. Stopping Night starts a fresh final sync immediately after writing. Live workouts and manual spot-check sync retain their connection behavior.

During a session, the service diagnostics include Wi-Fi request count, cumulative request time in milliseconds and whether a retry is pending. Android can keep Wi-Fi active for other apps or wireless debugging after BodyReadout releases it.

For a comparable battery measurement, use the same sensors and screen conditions for the same duration with debugging disconnected. Compare charge-counter change per hour, sensor coverage and acknowledged parts. App attribution after a mixture of tests and screen use is not an overnight rate.

## Compare Pixel and watch breathing signals · Pixel 1.15 and watch 2.6.7

1. Connect the paired Pixel and Mac over home Wi-Fi. Wear the watch off the charger. Check that all devices use automatic time and that Night, listening and workouts are stopped.
2. On the Pixel, open **BodyReadout → Today → Check your breathing**. To compare all three signals, tap **Set up camera + mic**. Allow camera and optional microphone access. In a quiet, well-lit room, prop the phone vertically and center your upper chest in the guide. A patterned shirt helps the tracker.
3. Tap **Start breathing check** on the Pixel only. Look for the Pixel timer and check the watch countdown, then rest both arms and breathe naturally. After the 10-second warmup the watch can sleep its display while tracking continues. A check started on the watch keeps the countdown visible. Keep the Pixel app visible for about 2 minutes 23 seconds, including watch startup and a short upload margin. Leaving cancels phone capture and requests that the matching watch check stop. The watch has its own automatic cutoff.
4. On the Mac, open **BodyReadout → Dashboard → Recordings → Breathing check → Compare breath counts**. Reopen the recording if the Pixel arrived later. Expand **Compare synchronized signals**. The old manual count fields are optional. A watch-only trial has no Pixel signals.

The signed request carries a random test ID. A trial is never joined by nearest time. The Mac aligns phone features to seconds 10–70 and 70–130 of the watch recording by wall-clock time. The Pixel timestamps the start from the paired Mac’s signed response and measures elapsed time with its monotonic clock. Each attempt excludes connection setup. It retries up to twice if the round trip exceeds 500 ms. A successful exchange bounds the timing uncertainty from that exchange alone to about 250 ms. Watch clock errors and sensor latency still limit alignment. The Pixel discards preview frames and microphone samples after reducing them to motion velocity and optional 100 ms sound levels. It queues these features privately until the paired Mac acknowledges them. The Mac stores the features in `breath-checks/<id>.json` and comparison in `benchmarks/<session>.optical.json`. These are sensitive measurements even without media.

The camera estimates vertical optical flow in six torso patches. Pixel 1.15 uses the median velocity with majority agreement. The microphone measures broadband energy in four 25 ms windows per block. It limits the contribution of narrow tones and discards clipped or effectively silent blocks. These changes apply to new captures only.

The Mac uses the median time and value in each occupied quarter second. It fits sinusoids at those times with a linear trend and limits the effect of extreme values. Gaps are never filled. Each minute needs 168 of 240 occupied bins, at least 30 bins per 15 seconds and no gap over 2.5 seconds. The estimator rejects weak peaks, competing rhythms, conflicting half-minute estimates, repeated dropout patterns and possible double counts. The watch analysis searches down to 2 cycles per minute to identify slow drift and requires the same two pulse features to support an estimate in both halves. The displayed coverage and pattern fit are descriptive and have no clinical accuracy calibration. Only rhythms from 8 to 30 cycles per minute are accepted from these Pixel channels. Sound can repeat twice per breath, and noise or camera shake can mimic breathing. The table compares independent estimates, with wrist motion shown separately. Weak or ambiguous windows stay blank. These experimental comparisons do not establish accuracy, detect apnea or validate sleeping measurements. They leave overnight settings and replay preferences unchanged.

## Green PPG battery trial · watch 2.6.3

Green PPG is **off for automatic and regular Night recordings**. To repeat the comparison, use **BodyReadout on the watch → Sleep settings → Start test**. Allow optical access if prompted. Wear the watch snugly off the charger and stay seated, breathing normally. Leave the screen completely off and disconnect debugging. Each phase starts with 45 seconds to settle, followed by five minutes of measurement. A screen wake or a long processing gap restarts the current phase. The test ends automatically after both phases, on charging, at the battery cutoff or after 20 minutes. No microphone is started. The ordinary Night schedule stays in place.

* The first phase uses your existing Night configuration. The second adds Samsung's continuous green optical channel at nominal 25 Hz. Source ID 91004 carries the original ADC count, Samsung status and sample time. The watch records the charge counter and elapsed time at each window boundary. It uploads after the test and keeps unacknowledged parts in its private queue.
* On the Mac, open **BodyReadout → Dashboard → Recordings → PPG battery test → Review PPG test**. Compare measured charge loss (mAh) and projected percent per hour. The projection divides the observed discharge rate by the 286 mAh usable capacity reported for this particular watch. Temperature, charge gauge resolution and background activity can affect short measurements. Upload costs are excluded. A short result under 9% per hour is preliminary. The test never enables PPG for a subsequent night.
* **Inspect the raw green pulse signal** shows ten seconds at a time. Flagged or missing values break the line. The timeline separates optical breathing estimates from motion estimates and Samsung imports. The Mac excludes this test from sleep history. The morning agent saves results in `benchmarks/<session>.optical.json`. The normal sensor export includes `optical_breathing.csv` and the original green events in `events.jsonl.gz`.
* The Mac analyzes a minute at a time. It rejects incomplete sessions, off-wrist intervals and poor sensor coverage. It removes one-second blocks with substantial movement and a half-second margin on either side, then keeps runs at least six seconds long. At least 36 quiet seconds and usable pulse cycles in both halves are required.
* **Pulse rhythms and excluded movement** shows the evidence for each minute. The Mac detects beats after removing slow drift, then fits sinusoids to pulse amplitude, optical baseline and beat spacing on the original clock. Each quiet run gets its own detrending. No gap is stitched or filled. Shared peaks are optical cycles per minute. They may reflect drift or movement. The respiratory estimate is restricted to 8–30 breaths per minute, also limited by pulse sampling, and requires agreement between features and support in both halves. Only accepted estimates feed the timeline and manual comparison. Confidence labels describe signal agreement, not clinical accuracy.
* The features share one waveform. Gaps cannot establish a breathing pause. This experimental method makes no apnea or treatment assessments. Background reading on respiratory modulation and combining signals is available in [Charlton et al.](https://pmc.ncbi.nlm.nih.gov/articles/PMC5390977/).

## Temperature, breathing and heartbeat timing

**Wrist** shows minute medians from the watch sensor after excluding nonzero status, missing values, out-of-range values and known awake or off-wrist samples. The raw export **watch_skin.csv** includes timestamps, instrument flags, wrist and ambient °C. **HC HRV** shows Health Connect RMSSD values separately from the Mac's interval analysis. Blank regions indicate unavailable or excluded samples.

In BodyReadout, select **Samsung skin temperature → Import + auto sync** for the read-only Samsung Health Data SDK series. The app stores start and end times, level and available range in °C. Skin temperature changes in Health Connect are a separate source, expressed relative to baseline. **Choose night** allows a single import. Stop automatic imports in the same dialog.

**Breathing rate → Import + auto sync** requests read-only access to Samsung respiratory rate through Health Connect. The Mac receives a check count, including zero or a read error, plus any shared records. Automatic imports run with automatic oxygen sync. If the watch only shows a sleep summary, no timed readings are inferred from it. Revoke Health Connect and Samsung read permissions independently.

**Est. rate** is an experimental local analysis of existing accelerometer samples. It looks for periodic wrist motion in quiet minutes. Each minute requires at least 500 samples and data in every 250 ms bin. The algorithm rejects large movement, off-wrist time and marked wakefulness. After detrending, a windowed power spectrum combines three axes. Peaks must be prominent within the 8–30 cycles/minute search range and agree within one cycle/minute across both halves. These heuristics are unvalidated and can miss real breathing or detect other movement. Gaps carry no information about breathing pauses.

### Heartbeat timing and optical pulse variability

**BodyReadout for Wear OS 2.6.7** keeps all selected sensor rates, the one-second coverage record and the 30-minute Night upload cadence. In **Sleep settings**, use **Turn on sensors** if the watch offers it. **Record → Blood oxygen → Night beats** also controls Samsung beat intervals outside an active session. Android pulse tracking continues independently. The battery check leaves the selected sensors and preferences intact, even when measured drain exceeds the target.

**Heartbeat timing** in the Mac report distinguishes four sources.

* Samsung interval reports preserve every interval, quality flag, order and report timestamp. A multi-report delivery with individual lists keeps its own report times. Samsung can instead group all the intervals at the start of a batch. Its first timestamp is not the time of each beat. The Mac keeps the batch bounds, using an approximate upper bound for older recordings with no explicit end. It never distributes grouped beats across minutes.
* Full-window RMSSD requires at least 30 adjacent differences and 80% usable intervals. An invalid heart status, flagged interval, nonpositive length or gap longer than 2.5 seconds between reports breaks adjacency. The report suppresses variability for incomplete files, known awake times and off-wrist periods. Inside a rejected batch the Mac separately lists uninterrupted runs of at least 31 unflagged intervals spanning at least 30 seconds. These exploratory results are excluded from full-window counts and the timeline. Run ordinal and elapsed duration identify each run within its containing batch. Its exact start is unknown.
* **PRV est.** is experimental pulse-rate variability from the existing raw optical stream. All processing runs on this Mac. No extra overnight sensor or SDK optical trial is started. A full, quiet minute needs continuous samples, pulse coverage, plausible cycles, pulse-rate agreement and consistent timing from two methods on the same waveform. Results use the steepest falling edge and are checked against half-amplitude crossings. Agreement is an internal signal check. It does not establish ECG accuracy. Unknown sensor layouts and rejected minutes stay blank.
* HRV readings imported via Health Connect remain separate.

The optical decoder applies only to the observed Samsung HR Raw Sensor layout on this SM-L505U. In mode 2 the bit pattern in float slot 6, interpreted as an unsigned integer minus 2²¹, matched the SDK green waveform in a simultaneous trial. This empirical mapping is undocumented and can change with firmware. Recheck after updates using a simultaneous short optical trial. Never infer intervals from rounded beats per minute.

**Export Sensor Data** includes original pairs in `beat_intervals.csv` and source-labelled results in `wrist_variability.csv`. For a short run, the exported window is its containing batch. A missing or mismatched interval flag is encoded as −999 from 2.6.7 onward. Older recordings used −1 for either a Samsung error or missing metadata. Both codes are rejected.

**Recording quality** shows the longest qualifying screen-off check, using charge-counter changes between recorded samples. It requires five uninterrupted minutes, off-charger readings, no recorded Wi-Fi request at the sample boundaries, no detected contact loss and regular screen-state ticks. The estimate uses this watch’s reported 286 mAh capacity. A short segment does not capture the cost of a whole night with uploads. Use the separate whole-session result for the 6–7% per hour goal.

Open **Morning Report.command** to compare these tracks with oxygen and audio. For shorter tests open **Recordings → Explore full timeline**. **Export Sensor Data.command** includes beat_intervals.csv, skin_intervals.csv, respiratory_rate.csv and the new interval fields in minutes.csv. The respiratory CSV contains only Health Connect records. Experimental motion estimates stay in the report.

## Manual paired night routine

1. Check the watch is connected in Galaxy Wearable. Charge the watch ahead of bedtime. The 15% cutoff remains in place. Open Samsung Health to refresh the watch connection. In BodyReadout, **Settings → What Samsung Health shares** opens Android health permission controls. Allow Samsung Health to write oxygen saturation and BodyReadout to read it. **Health data → Check now** displays each wake date separately. Automatic mode reports the checked interval and record count to the Mac even if no data is available. That status is independent of the stored percentages. A daytime reading can verify the connection but falls outside the overnight timeline.
2. Under **Settings**, choose **Skin temperature → Import + auto sync** for direct Samsung intervals when automatic sync is enabled. Use **Breathing rate** for Samsung data shared through Health Connect. Open **Other readings** for sleep stages, respiratory rate, HRV (RMSSD), and skin temperature changes on supported devices. Each requires separate read access, defaults off and depends on Samsung sharing the record type. Disable the optional selection to stop importing that type. Existing data stays on the Mac. Local files contain personal measurements.
3. With the Mac and both receivers running, home Wi-Fi connected and the watch nearby, turn on **Sleep → Record with my watch**. Tap **Start night** with everyone's consent. The Mac signs a short-lived request for your watch. The Pixel opens it via Wear OS. Check the watch says NIGHT and has a pulse. A sent command cannot confirm sensor startup. If needed use **BodyReadout on the watch → Record → Night** directly.
4. **Stop night** stops the microphone and requests a stop for the watch session started by the same button. Check the watch, especially after connection loss or app restarts. Stop any manually started session on the watch. The phone queues scores separately from any temporary audio buffer. The watch has an independent queue. Automatic control requires both current apps and a working Wear OS connection.
5. **Morning Report.command** opens the latest local report. **Data quality** also lets you add and remove awake intervals for the latest night. The Mac login agent checks every five minutes, retains the longest eligible Night recording of at least ten minutes for each wake date and regenerates reports when late data arrives. Reports are under `~/Library/Application Support/BodyReadout Health/reports`. The login agent is `~/Library/LaunchAgents/io.github.davo20019.bodyreadout.morning.plist`. It relies on this project's absolute path and the receiver processes. If the Mac restarts check that both receivers are running before bed.

The trend uses up to 14 prior qualifying nights with at least two hours of data, a stop, all parts and enough pulse samples. A reference appears after three. One-off sound matches are included. A gap of more than ten seconds between matching windows starts a new group. Marked awake intervals and missing audio break groups. The before/after values each need 15 measurements within 30 seconds. Oxygen in a sound group uses the median of overlapping Samsung intervals, falling back to individual samples within the group. A reported range cannot time a low within the interval. Battery drain is based on displayed charge changes during unplugged sessions of 30 minutes or longer. Raw signals are never converted into oxygen, sleep stages or respiratory rate.

## Night sounds and automatic oxygen sync

BodyReadout for Android 1.7 keeps the existing pairing on an in-place update. Update after stopping the microphone. Tap **Settings → Bring in new nights** once to opt in, then grant the Android read permissions for oxygen saturation and background access. This starts with the most recent complete evening-to-noon window and the current night. Android schedules checks over Wi-Fi about hourly and may defer them during idle periods. The app rechecks up to three nights for late or corrected records, skips unchanged data after the Mac acknowledges it, and retries failures. Turn off sync in Settings to cancel the scheduled jobs. Empty results cannot supply oxygen estimates. Manual preview remains available.

**Start listening** starts a microphone session you can see and stop. Automatic oxygen sync never starts a microphone. With **No audio**, BodyReadout discards audio after each short window. It sends model scores to the paired Mac, retrying queued batches. Night Review shows the latest sound delivery independently of the watch. When a matching watch recording arrives, Night Review plots estimated snore and cough seconds per minute beside the watch signals. A window above the model threshold is a possible sound match and may have come from another person. No sound export or Digital Wellbeing transcription is necessary.

## Replay on the Mac

Choose **Sleep → Keep sound → Snoring clips**, or **Full night** for about 920 MB per eight hours. **No audio** is the default. Starting in 1.21, the phone remembers Mac audio and Delete after across sessions and in-place updates. Select them once when upgrading from an older version. Saving audio still requires confirmation for each session. Confirm everyone consents before starting the microphone. Clips include up to five 975 ms windows before and after a possible snore, including any other sounds in the room. Earlier score-only sessions cannot be replayed.

Keep the Mac awake and the phone plugged in on home Wi-Fi. Listening runs for up to 12 hours. At 15% or less, it can start and continue while the phone is charging. If charging stops at that level, listening stops and requires a manual restart. Audio is buffered in phone memory, sent via authenticated TLS and saved in encrypted blocks in the Mac's private BodyReadout Health/audio directory. Connection loss, microphone contention, power loss or stopping with a backlog may leave gaps. Check the phone's saved, pending and lost batch counts. Audio expires after 1, 7 (default) or 30 days, measured from each block's end. The running receiver checks for expired files every five minutes. Scores and health records remain. The Mac account has access to both the files and their AES-GCM key at BodyReadout Health/private/replay.key. Consider that when configuring backups. Backup copies are outside the receiver's cleanup.

Open **BodyReadout → Dashboard → Timeline**. Choose **Play** beside a sound group or select a minute with a mint bar. The local player shows pulse within one second and any overlapping oxygen interval, with a timed sample as fallback. **Review Nights.command → Audio replay** also lists phone-only or short sessions. Static HTML reports contain no audio.

## Samsung Health Data SDK for overnight oxygen

For this private development build, obtain the [Samsung Health Data SDK](https://developer.samsung.com/health/data/process.html#SDK-download) under Samsung's terms and place the separately licensed AAR in `night-phone/app/libs/samsung-health-data-api-1.1.0.aar`. Keep the AAR and paired APK out of the public repository. Check Samsung's partnership requirements before distribution.

On the Pixel, open **Samsung Health → Settings → About Samsung Health** and tap the version quickly ten times. Enable [developer mode for data read](https://developer.samsung.com/health/data/guide/developer-mode.html). Leave the write access fields empty. Choose **BodyReadout → Samsung oxygen graph → Import + auto sync** with automatic oxygen sync enabled, or **Choose night** for one wake date. Grant read access for blood oxygen. To end the scheduled interval import, choose **Stop auto import**. Revoke access in Samsung Health to end read access.

The Samsung data path is independent of Health Connect's individual percentages. Interval start, end, level, minimum and maximum are stored in BodyReadout Health/health and exported to oxygen_intervals.csv. The duration and coverage depend on Samsung's records. Review Nights lists all imported intervals. In the morning report, the detailed chart preserves gaps. Minute CSV summaries group intervals by their start minute. No interval is converted into per-second readings.

## Preview blood oxygen on the Pixel

In BodyReadout on Android 14 or newer, choose **Preview blood oxygen**. Select the date you woke up, then tap **Preview readings**. The query runs only when requested and reads oxygen saturation from Samsung Health in Health Connect. It requires no microphone, sleep, background health or Health Connect write access. The preview works before pairing. It defaults to today’s wake date, using 6 PM the previous day through noon in the phone's time zone, or the current time for an unfinished window. This time window can include awake readings.

The preview lists each available timestamp and percentage. One point does not establish a nightly average. If the list is empty, check that Samsung Health has synced and can share oxygen saturation in Health Connect. The app cannot recover values Samsung Health did not share.

After pairing, tap **Send readings to Mac** in the preview. The phone sends only the selected window, source, timestamps and percentages over authenticated TLS. The Mac acknowledges after saving the complete snapshot in its private BodyReadout Health/oxygen folder. Repeating the same import replaces that window. In manual mode, a failed send can be retried from the preview.

In **Review Nights.command**, use **Refresh**. All oxygen readings shows exact times even without a matching watch recording. A matching Night recording shows oxygen medians on the same minute axis as watch and sound signals. Expand its oxygen details for exact values with the pulse and possible snoring from that minute. Export Sensor Data writes oxygen.csv in UTC and includes SpO₂ medians and counts in minutes.csv. These files contain personal health data.

## One night in Night Review

1. Leave the Mac on power with its lid open and the home network connected. An overnight receiver already running under launchd owns port 18772. On later nights, if that receiver has been closed, open **Receive on Mac.command**. Use only one watch receiver.
2. Wear the watch, open **BodyReadout on the watch → Record → Night**, then let the screen turn off. The watch stores heart rate, a Samsung channel named `hr_raw` if enabled and available, accelerometer, light and wrist-contact events. Night normally requests Wi-Fi every 30 minutes and when you tap Stop. There is no live pulse stream in Night. Some watch sensors only report changes.
3. Optionally open **BodyReadout** on the paired Pixel and tap **Start listening**. Allow microphone access only with everyone’s consent. Plug the phone in and leave it bedside. The independent controls remain available even if the coordinated start fails. No need to transcribe Digital Wellbeing results. The phone independently runs a sound model on short windows and sends timestamps, microphone coverage and scores. Saved audio is optional. Room sounds and another sleeper can trigger the model. If the mic is unavailable, check other mic users, including Digital Wellbeing. Neither sound scores nor watch pulse provide oxygen measurements, breathing pauses or a rhythm diagnosis. Automatic oxygen checks run independently from listening.
4. In the morning stop both recordings. Give the watch time to finish syncing. Open **Review Nights.command**, then select the watch recording by its start time. Use Refresh to see new batches. The charts share a time axis, including across midnight. The phone's scores appear when there is a matching watch interval. Blank minutes mean no usable data. The score cutoff of 0.5 is a heuristic. Never use it to adjust treatment.
5. **Export Sensor Data.command** writes local CSV minute summaries, a session registry and compressed watch sensor events for offline analysis. It excludes journal entries. Keep files private.

### Data and battery

The private directory is `~/Library/Application Support/BodyReadout Health`. It holds receiver credentials, `sessions` (gzip watch parts), `sound` (phone score batches), the optional morning journal and battery benchmarks. The receiver flushes parts to disk before acknowledgment. Unacknowledged watch parts are retried at the next recording sync, including after a disconnection. No files are uploaded by these tools to a cloud service. A separate program reading the archive can have its own sharing policy.

Night uses a partial CPU wake lock and an app-specific battery optimization exception. The watch stops at 15% battery, after 15 hours or if storage is insufficient. Allow for the charge used during sync. A short test between uploads cannot predict full-night runtime. The one-time armed measurement waits for 30 seconds of darkness and pulse contact, then measures five minutes on battery without changing sensor settings. It uses the watch's estimated 286 mAh battery capacity. The Day profile is independent. The original three-minute trial of the high-rate profile used 3.692 mAh in approximately 183 seconds.

### Live workouts

Choose **Wi-Fi** from the watch home screen for live pulse with no archive. **Run with BodyReadout.command** is an alternative to the standalone receiver and the usual tracker launch. Start it only between workouts after closing other receivers. It supplies pulse to active workouts. The dashboard may share readings on the LAN. **BLE** is for nearby Bluetooth receivers. The same receiver stays approved until Stop. A new unresolved address needs a new approval.

### Local software

The Android projects require Java 17 and Android SDK 36. Run `./gradlew :wear:assembleRelease` for the watch or `./gradlew -p night-phone :app:assembleRelease` for the phone. These private builds use this Mac's local Android SDK signing key. Keep that key private. The phone build requires an external mac.txt asset with the LAN address and base64 public certificate on separate lines. Neither private key nor bearer token is in the APK. The phone uses a separate TLS score receiver on port 18773. Automatic local installation is optional. `phone_install.py` serves the local APK to the specified phone IP and issues a single-use code for 20 minutes. Use only on a trusted network. The Mac must be reachable at the configured address.

BodyReadout uses [Google YAMNet](https://www.tensorflow.org/hub/tutorials/yamnet) with [the TensorFlow Lite classification model](https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/audio_classification/android/lite-model_yamnet_classification_tflite_1.tflite). Its embedded label indices are 38 for snoring, 42 for cough and 36 for breathing. Scores are uncalibrated sound estimates. They cannot measure airway obstruction or identify a particular person.

## Optional Bluetooth setup

1. On the watch, open BodyReadout and tap BLE.
2. Start broadcasting on the watch and grant the app heart rate and nearby device permissions if prompted. Use a private space. Other receivers nearby may be able to access the signal.
3. Between workouts, double-click **Connect Watch.command** on this Mac. Allow Bluetooth access for Terminal if prompted. Select only your own device. If you're unsure which one is yours, stop the broadcast and repeat the scan to check which entry disappears.
4. The helper checks three nonzero heart rate messages and disconnects. It does not store those readings. Type YES only if you want to add the device name to BodyReadout. The tracker saves workout readings and its dashboard may expose them to others on your local network.
5. Quit and reopen BodyReadout from ~/Applications after saving. Restart the broadcast before each workout. Begin a bike or treadmill workout and check the tracker dashboard for heart rate. The tracker only looks for a heart rate sensor while a workout is active. Stop broadcasting afterward.

If no signal appears, check the fit, Bluetooth and sensor permissions. Disconnect other receivers and restart the broadcast. The app may need to remain active. The test checks data delivery and cannot verify sensor accuracy or identity. No Samsung account, firmware changes or developer settings are required by this helper.

To undo, remove the new first line beginning with `heart_rate =` in `~/Library/Application Support/BodyReadout/config.toml` and restart BodyReadout. The helper also leaves the original settings in a private backup beside that file. It refuses to overwrite an existing heart rate setting.

This folder uses the Python environment and Bluetooth parser in the BodyReadout project root. To run the simulated checks from this directory, use `../.venv/bin/python -B -m unittest -v`.


## Cuff investigation

On a phone running the local history server, open **Today → Blood pressure → Cuff investigation**. Tap the placement button to set the cuff arm, watch wrist and ring hand. All three start as unknown. A cuff can alter the downstream optical signal on the same arm. The report marks this limitation and retains placement with each new result. Earlier readings keep their original metadata.

For a routine measurement tap **Prepare watch**, unlock the paired watch and check its status. On supported watches grant sensor permissions if desired. When ready, tap **Mark start** just before using the cuff. Stay still and tap **Mark end** once the result appears. Use **Cancel session** to stop. The session expires after three minutes. The phone records user markers, never an assumed inflation interval. A fresh result ends the dedicated sensor capture before an optional follow-up ECG. Other workouts, night sessions and ECGs are left alone. Community watch builds provide motion data without the Samsung SDK.

New readings show cuff movement and fit status when the device reports those capabilities. Missing support, unknown support and clear warnings are distinct. Both flagged and unflagged results appear. Use **Older** and **Newer** to compare. Only a completed recording with a matching ECG request can appear as linked. The app refreshes after sync. A batch crossing a boundary cannot locate an individual beat. A change of at least 20% of the median interval between adjacent valid intervals is shown descriptively, even if it falls below the broader review threshold. Watch pulse intervals and optical readings can share a sensor. Motion, gaps, same-arm use and missing clock checks limit the comparison. Results cannot establish the cause of a cuff flag or diagnose a heart rhythm.

**Import continuous ECG** accepts an uncompressed single-channel CSV with the exact header `timestamp_ms,ecg_mv`, a strictly increasing Unix time in milliseconds and finite voltage in millivolts per row. Up to 100 million rows are accepted. Imported samples are part of private history and excluded from assistant tools. The amplitude overview displays gaps and uses the file clock without correction. Keep the original recording for clinical review.

With analysis, individual pressure readings and watch recording, interval and raw permissions, **investigate_cuff_event** compares one reading with up to 100 recent readings, including unflagged measurements. Offset zero selects the latest result. Watch history is limited to 90 calendar days. Ring and ECG results require their respective permissions. Existing clients can opt in through **Add event reports**.

## Watch interval review with ChatGPT

On supported Samsung builds, open **ECG waveform** on the watch or let the paired phone prompt you. The phone’s **Blood pressure → Watch ECG prompt** switch defaults on. After the phone saves a new A&D cuff reading with an irregular pulse flag, it sends a signed request through the paired Wear OS connection. The newest reading must be less than two minutes old. Guest readings and duplicate deliveries do not trigger an alert. The watch vibrates twice and opens ECG when unlocked and idle. If busy or locked, use the short-lived watch notification when available. A disconnected watch can miss the prompt.

Sit still with your arm supported. Within 12 seconds of the prompt, lightly touch the upper Home key with a finger from your other hand and keep contact until the countdown ends. No Start tap is needed. The foreground sensor window lasts up to 29 seconds including the wait for contact. Only samples from confirmed contact onward are retained. Canceling, leaving the screen or providing less than ten seconds of contact saves no recording. **Test watch prompt** checks vibration and contact without saving anything.

After watch sync, the matching flag in **Blood pressure → Ring comparison** has a **View ECG waveform** button. Each request reserves a unique session ID, so a separate manual ECG is never assigned by proximity. An ECG taken later may miss the event. Neither the flag nor the waveform provides a diagnosis.

**Record → Blood oxygen → More sensors → Day beats** adds intervals to the next **Record day** sessions. This preference starts off and can use extra battery. It leaves Night beats and the low-power All-day pulse service unchanged. The latter retains one pulse sample per minute and cannot supply beat intervals.

With analysis, watch recordings and raw watch access, the MCP server offers five read-only reports. Existing trusted pairings retain their saved tool lists. To opt in on the phone open **Phone server → AI clients → Add event reports**, review the list, then refresh the assistant connection. Sources without permission stay excluded.

| Report | Use |
| --- | --- |
| `rhythm_summary` | Compare assessed windows, intervals and reasons for exclusion. |
| `rhythm_trends` | Group counts by local date of the first report in each window. |
| `rhythm_events` | Page through windows with frequent large changes in reported pulse intervals. |
| `ecg_recordings` | Locate ECGs by recording and sensor number. Review packet contact and sequence gaps. |
| `rhythm_correlations` | Match `ecg`, `variation` or authorized `cuff` events with nearby approved measurements. Use `cardiac_event_context` for details. |

Reports include the review criteria. Each batch keeps its reported time range. Separate reports are grouped for up to 30 seconds. The calculation skips unreliable intervals and excludes windows with movement, missing motion data, reported loss of wrist contact or insufficient coverage. These experimental thresholds describe variation. They have no established clinical accuracy and trigger no medical alerts. The percentage is a fraction of assessed windows, never time in arrhythmia. Missing dates are unknown. A timestamp match cannot establish cause.

## ECG research

Open **BodyReadout → Dashboard → ECG research** or press **⌘2**. Select a recording, switch between the raw and filtered views, and click an interval to inspect its two candidate peaks. **Check for new ECG** loads the newest completed watch capture. The source and synthetic fixtures are in [ecg-research](ecg-research/README.md). The analyzer makes no rhythm diagnosis.

BodyReadout for Wear OS displays electrode contact during ECG collection. The watch keeps its private copy until the paired receiver confirms a durable write or verifies an exact match for the session and SHA-256 checksum. If confirmation is lost, use **Record → Blood oxygen → Sync saved data**. Cuff-linked recordings use the paired phone as their receiver.
