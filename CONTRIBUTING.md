# Contributing to BodyReadout

Start a branch from current main. Keep related tracker, receiver and companion changes together. Use synthetic examples, including fabricated sensor packets and images. Keep local notes, credentials and SDKs outside tracked sources. See [Security](SECURITY.md) before reporting a privacy issue.

## Device SDK

Start with the Bluetooth service and measurement characteristic. Two different brands may already work with the same integration. Try the existing scan on the phone first. Search by model, protocol or UUID with `bodyreadout list-integrations H10` or `bodyreadout list-integrations 1826`. A search match is a hint. Support depends on the exact model, firmware and packets it sends.

### Ask a coding agent

Give an agent with repository and terminal access the model number or a cropped photo of the model label. Cover serial numbers, QR codes, Bluetooth addresses and personal readings. You can use this prompt.

> Help me connect this device to BodyReadout. Follow the Device SDK guide in CONTRIBUTING.md. Identify the model and check whether an existing profile already works. Verify the protocol and units from public documentation. If evidence is missing, tell me exactly what you need and leave any prototype in simulation mode. If a new adapter is needed, generate it with the CLI and use synthetic tests. Run the simulation and show me which readings and MCP permissions it uses. Explain how to compare a reading with the device. Leave installation and permission changes to me.

### Try the SDK offline

Use Python 3.11 or newer and JDK 17. From a source checkout in an activated virtual environment, run

```sh
python -m pip install -e .
bodyreadout list-integrations
bodyreadout create-integration demo_bike --profile bike --custom
bodyreadout test-integration demo_bike
bodyreadout simulate-integration demo_bike
bodyreadout test-integration --all
```

The demo should report `km_per_hour=10.0` and the `live` and `training` permission groups. The simulator compiles the phone parsers and checks the phone MCP tool metadata against fresh, empty and pinned grants. It runs locally without pairing, reading personal history or changing an assistant's permissions. Review third-party Java before running it. The harness executes ordinary source code with your account's privileges.

### Add a device

Choose the smallest change that fits.

| What the device sends | What to do |
| --- | --- |
| Standard Bluetooth data on the standard endpoints | Use the existing integration. Add a verified model to the manifest's optional `aliases` list for search. |
| Standard notifications on different UUIDs | Run `create-integration` with the profile and both `--service` and `--characteristic`. The manifest is enough. |
| Custom notifications carrying a supported measurement | Add `--custom` and implement the generated Java adapter and example. |
| Pairing commands, session setup, stored records or a new measurement type | Use a native driver and the [phone measurement contracts](pulse/README.md#connecting-another-model). New measurements need storage, validation and permission review. |

Each integration lives in [src/bodyreadout/device_sdk/integrations](src/bodyreadout/device_sdk/integrations). Use a lowercase folder ID with letters, digits and underscores. The CLI defaults to `heart_rate`. Available Android notification profiles are

| Profile | Normalized Bluetooth packet | Standard service / characteristic |
| --- | --- | --- |
| `bike` | FTMS Indoor Bike Data | 1826 / 2AD2 |
| `treadmill` | FTMS Treadmill Data | 1826 / 2ACD |
| `rower` | FTMS Rower Data | 1826 / 2AD1 |
| `elliptical` | FTMS Cross Trainer Data | 1826 / 2ACE |
| `heart_rate` | Heart Rate Measurement, with optional measured RR ticks | 180D / 2A37 |
| `plx` | PLX Continuous Measurement for live view | 1822 / 2A5F |

1. Set the public model name and documented 16-bit or 128-bit Bluetooth UUIDs in `manifest.json`. Use one integration per distinct service and characteristic pair. A name alone never selects a workout decoder.
2. For a custom format, replace the demo envelope in `Adapter_<id>.java`. A new adapter is created for each connection. Return standard bytes in wire units or `null` for invalid or incomplete input. Validate lengths, flags, units and contact state. Never synthesize RR intervals from BPM. Keep Bluetooth control, storage, networking and permissions outside the decoder.
3. In `Example_<id>.java`, generate a synthetic notification with the expected values. Override `public String expected(String standard)` for different outputs, such as `"bpm=75 rr_ticks=[]"` for a BPM-only device. Run both SDK checks. The example stays out of the app. Air11's SDK check covers discovery only. Its session tests run in the Android suite.
4. After review, set `simulator_only` to `false` in your local checkout and [build the phone preview](README.md#quick-start-on-android). Gradle registers enabled integrations at build time. The desktop collector shares the standard workout manifests and keeps its existing subscription allowlist. A new phone adapter uses the phone's existing recording and reporting path for that profile. Only approved readers appear over MCP.
5. Check discovery, a reading and its units against the device, disconnect and reconnect, then check the relevant report with permission enabled and disabled. State what was tested on hardware in the pull request. Keep photos, captures and personal measurements out of the repository.

## Local verification

Use Python 3.13 in a virtual environment, Node 22, stable Rust supporting edition 2024, JDK 17 and Android SDK 36. On Windows set `$env:PYTHONUTF8="1"` before running Python. Keep testing separate from a live archive. Set `BODYREADOUT_HEALTH_HOME` and `BODYREADOUT_HOME` to empty private test directories.

```sh
python -m pip install -e ".[ai,pulse,tv]" pytest build
python -m pip check
python -m pytest -q tests
python -m pytest -q pulse
node pulse/ecg-research/test.js
python -m build --wheel
```

For Android follow [the companion instructions](pulse/BUILD.md#android). On Linux or macOS test the actual MCP relay with provider code excluded.

```sh
cargo build --manifest-path integrations/aidaemon-meals/ci/Cargo.toml
python integrations/aidaemon-meals/verify.py --off
```

The optional live AIDaemon adapter needs the matching AIDaemon source at the path in its Cargo manifest. It is outside the public test matrix. Never supply provider credentials to CI. The Mac lane builds and smoke-tests the menu bar bundle without installing it, compiles the Swift launcher and type-checks the icon generator. Run `actionlint .github/workflows/*.yml` after workflow edits.

Stage specific files. Inspect `git diff --cached`, run `git diff --cached --check` and `python tools/check_pulse_sources.py`. After committing, check the full outgoing range with `python tools/check_pulse_sources.py origin/main..HEAD` against an up-to-date base. Stop on a finding. The checker prints file names only. Review the contents privately and resolve the cause. Keep the explicit path list narrow.

## Maintainer setup

Enable Actions and the dependency graph. Require CI on pull requests to main, review workflow changes, restrict version tags to maintainers and enable private vulnerability reporting. Dependabot checks the listed ecosystems weekly. Pull requests run dependency review for new high or critical vulnerabilities. Pull request jobs have read-only repository permissions and use no release keys.

Create a GitHub environment called `release`. Restrict deployment to protected version tags and require a reviewer. Store a dedicated Android release keystore outside the repository. Set environment secrets `ANDROID_KEYSTORE_BASE64` (single-line base64), `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`. Set environment variable `ANDROID_CERT_SHA256` to the independent signing certificate fingerprint in hex without separators. Protect and back up the key for future updates. Never use a developer debug key.

## Release procedure

1. Match the host version in pyproject.toml and the tracker package. Increment changed Android version codes and names. Add a matching heading to CHANGELOG.md. Keep existing storage and pairing behavior compatible.
2. Run CI and rehearse `python tools/release.py vX.Y.Z .local/draft` using a new output directory. It packages HEAD. Review archive contents and licenses. Check the compatible device versions in RELEASE.md.
3. After review, a maintainer can tag the approved main commit with its matching `vX.Y.Z` and publish that tag. The release workflow checks main ancestry, reruns CI and creates portable packages. Approve signing only after reviewing the commit and workflows. Unsigned build artifacts expire after one day.
4. Review the resulting **draft**. Verify SHA256SUMS with `shasum -a 256 -c SHA256SUMS` or compare `Get-FileHash` output on Windows. Check APK signatures with Android build tools and compare the certificate fingerprint with an independent copy. Test clean installs and upgrades, QR pairing, sync, offline retry and real device permissions. Review generated notes for privacy. Publish manually only after verification.

The ZIP contains the full source tree for the browser host and companions. The wheel contains Python packages. The release does not publish to PyPI, app stores or any device. Native installers and notarization are outside this workflow.
