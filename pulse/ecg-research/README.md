# BodyReadout Dashboard ECG research

A dependency-free JavaScript experiment for short, manually acquired Galaxy Watch ECG recordings. MIT licensed. The license covers this directory only. Samsung SDK binaries, watch applications and personal recordings are excluded. No telemetry or classifier is included.

## Run locally

With Node.js 20 or later, run `node test.js` for generated fixtures. To analyze a local JSON array in your own program, call `require('./analysis.js').analyze(rows)`. The function runs entirely in memory. Keep personal input files outside source control.

Each input row is an array of five numbers in acquisition order. The fields are elapsed watch milliseconds, app status (0), voltage in mV, packet sequence, and lead-off status. In this watch format, the first of ten rows carries the sequence (0–255) and lead-off status (0 for contact). The remaining nine repeat the timestamp and use −1 in both packet fields. See [Samsung's ECG data format](https://developer.samsung.com/health/sensor/api-reference/com/samsung/android/service/health/tracking/data/ValueKey.EcgSet.html).

`raw` and `filtered` retain sample order. Each sample is 2 ms at 500 Hz. `contact` counts samples with contact. Packet breaks disable timing and are drawn in red. The horizontal axis is sample time, so missing packets do not add elapsed time to this axis. `span` uses a start-inclusive and end-exclusive sample range. `peaks` contains zero-based candidate peak indices. `rr` contains consecutive differences in ms. `bpm` is 60,000 divided by the median difference, rounded to the nearest integer. When checks fail, `bpm` and `medianMs` are null and `reason` explains why.

## Methods and limits

Each contact run is smoothed with two centered 7-point averages. The display subtracts a centered 201-point mean. The detector excludes the first 5 seconds of capture and at least one second after contact begins. Half-second windows with very little variation, a large range or large baseline jumps are discarded. The longest remaining segment must span 10 seconds. A separate centered 61-point baseline is subtracted for peak detection. Dominant polarity, robust amplitude thresholds and a minimum 280 ms spacing select candidates. A median template tests shape consistency. The first and last 250 ms of the selected segment are excluded. No gap is filled with a guessed beat.

Thresholds are exploratory, chosen during development with synthetic data and inspection of short watch traces. Pattern consistency can exclude genuine atypical beats, and repetitive artifacts may pass. This algorithm has no clinical validation and cannot identify or exclude AFib or any medical condition. It is unsuitable for treatment decisions.

## Dashboard adapter

`viewer.js` and `viewer.css` integrate with BodyReadout Dashboard. Load the scripts in the order analysis then viewer, supply a section with ID `ecg`, and call `ECGView.open()`. The local viewer expects authenticated same-origin routes `ecg-list` for an array of objects with id and at (Unix milliseconds), and `lab/<id>` for sample arrays. The portable analysis module and tests can be used independently.
