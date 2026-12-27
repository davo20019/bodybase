# Contributing to BodyReadout

Start a branch from current main. Keep related tracker, receiver and companion changes together. Use synthetic examples, including fabricated sensor packets and images. Keep local notes, credentials and SDKs outside tracked sources. See [Security](SECURITY.md) before reporting a privacy issue.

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
