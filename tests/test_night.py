import json

from test_watch import ID, part

from workout_tracker import night

T0 = 1_800_000_000


def test_jump_needs_a_sustained_rise():
    calm = [(t, 60) for t in range(300)]
    assert night.jumps(calm) == []
    assert len(night.jumps([(t, 80 if 120 <= t < 150 else 60) for t in range(300)])) == 1
    assert night.jumps([(t, 120 if t == 120 else 60) for t in range(300)]) == []
    assert night.jumps([]) == []


def test_drops_are_grouped_and_split():
    assert night.drops([(0, 95), (60, 88), (120, 86), (180, 95), (240, 89)]) == [[60, 120, 86], [240, 240, 89]]
    assert night.drops([(0, 88), (1000, 88)]) == [[0, 0, 88], [1000, 1000, 88]]


def test_a_night_joins_every_source(tmp_path, monkeypatch):
    monkeypatch.setenv("WORKOUT_TRACKER_HOME", str(tmp_path / "home"))
    home, ns = tmp_path / "pulse", 1_000_000_000
    part(home / "sessions", 0, [f"{t * ns} 0 3 {80 if 1800 <= t < 1830 else 60}.0" for t in range(4000)] + [f"{t * ns} -1 0 1 1" for t in range(4000)]
         + [f"{3000 * ns} 2 3 0.0", f"{3120 * ns} 2 3 1.0"])
    for name, doc in {"sound/a/0.json": {"frames": [[(T0 + t) * 1000, 9000 if 1700 <= t < 1760 else 0, 0, 0] for t in range(4000)]},
                      "health/1-stage.json": {"records": [[T0 * 1000, "light", (T0 + 1800) * 1000], [(T0 + 1800) * 1000, "awake", (T0 + 1860) * 1000],
                                                          [(T0 + 1860) * 1000, "deep", (T0 + 3900) * 1000]]},
                      "oxygen/1.json": {"kind": "oxygen-v1", "records": [[(T0 + t) * 1000, 85 if t == 1780 else 96] for t in range(0, 3900, 20)]},
                      "oxygen/2-spot.json": {"kind": "watch-spot-v1", "records": [[(T0 + 5) * 1000, 70]]}}.items():
        (home / name).parent.mkdir(parents=True, exist_ok=True)
        (home / name).write_text(json.dumps(doc))
    [n] = night.nights(base=home / "sessions")
    (tmp_path / "home/morning-notes.csv").write_text(f"night_of,cpap,rested_1_to_5\n{n['night_of']},yes,4\n")
    [n] = night.nights(base=home / "sessions")
    assert (n["pulse_jumps"], n["pulse_jumps_after_snoring"], n["wakeups"], n["off_wrist_minutes"]) == (1, 1, 1, 2)
    assert n["oxygen_drops_below_90"] == 1 and n["oxygen_lowest"] == 85  # the awake reading of 70 is left out
    assert n["morning_notes"]["cpap"] == "yes" and "rested: 4 of 5" in night.text([n])


def test_missing_sources_are_not_zeros(tmp_path, monkeypatch):
    monkeypatch.setenv("WORKOUT_TRACKER_HOME", str(tmp_path / "home"))
    part(tmp_path / "sessions", 0, [f"{t * 1_000_000_000} 0 3 60.0" for t in range(4000)])
    [n] = night.nights(base=tmp_path / "sessions")
    assert n["snoring_minutes"] is None and "oxygen_lowest" not in n and "possible snoring: no data" in night.text([n])
