import os
import subprocess
import sys

import pytest

from workout_tracker import config


def test_template_is_valid_and_empty(tmp_path):
    assert config.load(tmp_path / "config.toml") == config.Config()


def test_reads_machines_and_weight(tmp_path):
    f = tmp_path / "config.toml"
    f.write_text('weight_lb = 100\n[[machines]]\nkind = "bike"\nname = "X"\nresistance_scale = 0.5\n')
    c = config.load(f)
    assert c.machines == [config.Machine("bike", "X", 0.5)]
    assert c.weight_kg == pytest.approx(45.36, abs=0.01)


def test_unknown_kind_is_rejected(tmp_path):
    f = tmp_path / "config.toml"
    f.write_text('[[machines]]\nkind = "rower"\nname = "X"\n')
    with pytest.raises(ValueError):
        config.load(f)


def test_non_ascii_settings_load_in_an_ascii_locale(tmp_path):
    # Packaged macOS apps start with an ASCII locale.
    (tmp_path / "config.toml").write_text("# N\u00b7m\n", encoding="utf-8")
    env = {**os.environ, "WORKOUT_TRACKER_HOME": str(tmp_path), "LC_ALL": "C",
           "PYTHONUTF8": "0", "PYTHONCOERCECLOCALE": "0"}
    subprocess.run([sys.executable, "-c", "from workout_tracker import config; config.load()"], env=env, check=True)
