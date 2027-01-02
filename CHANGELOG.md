# BodyReadout changes

## Android phone-only preview 1.33

- Add a standalone community APK for Android 12 and newer. The signed preview has its own history and installs alongside the companion and debug preview.
- Keep private device libraries and the optional sound model out of the public build.

## 0.6.0

- Add a Device SDK with a shared Bluetooth catalog, Android adapter templates, synthetic packet simulations and read-only MCP permission checks.
- Add a phone-hosted preview, local history transfer, assistant permissions and a Mac bridge. Existing assistant pairings retain their approved readers.
- Support Polar H10 chest ECG, measured Bluetooth RR intervals, live oximetry and O2Ring S recordings. Chest recording on contact is opt-in.
- Expand the watch and phone workout displays, offline sync and sleep recording controls. Add home readings and analysis reports to the local dashboard.

## 0.5.0

- Rename Bodybase to BodyReadout everywhere: the phone and watch apps, the Mac apps (BodyReadout and BodyReadout Dashboard), the package, command, data folders, environment variables and MCP addresses. Android package IDs and the pairing protocol are unchanged, so existing pairings keep working.
- Bring workout tracking, private browser review, the MCP server and both companion apps into one release.
- Add experimental Linux and Windows hosting with platform-specific data folders and a combined receiver command.
- Pair phones by scanning a local QR and entering a separate code. Existing pairings remain stored on the phone.
- Build community apps without licensed Samsung libraries. Import the sound model on the phone when needed.
- Redesign the phone and watch apps for people who are not technical. The phone opens on your latest readings, fetched from the paired Mac, in light or dark. The watch is one list in plain words. Both use the Atkinson Hyperlegible typeface, and a test holds their colors to WCAG AA contrast.
- Show blood sugar history on the phone: a chart, your usual range for each time around food, the two-week change, and the meal, sleep or workout before each reading.
- Add optional phone use: time per app and unlocks, next to measured sleep, on the phone, the dashboard and over MCP. Off by default. Apps can be hidden and past days deleted.
- Log a meal with up to four photos and typed or spoken notes. Speech is turned into text on the phone. Notes from this version are shared with the meal agent you connect; older notes stay private. Keep the labels of usual foods for one-tap logging.
- Add optional daily release notifications, synthetic tests and a draft release process with signed APKs and checksums.
