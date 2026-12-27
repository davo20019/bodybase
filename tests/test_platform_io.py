import os
from pathlib import Path
import sys

import pytest

from pulse_insights.platform_io import data_path, lock, private_dir, private_file, sync_dir


def test_data_locations(tmp_path, monkeypatch):
    monkeypatch.delenv('BODYREADOUT_HEALTH_HOME', raising=False)
    monkeypatch.delenv('BODYREADOUT_HOME', raising=False)
    monkeypatch.setattr(sys, 'platform', 'darwin')
    assert data_path('pulse') == Path.home()/'Library/Application Support/BodyReadout Health'
    monkeypatch.setattr(sys, 'platform', 'linux')
    monkeypatch.setenv('XDG_DATA_HOME', str(tmp_path))
    assert data_path('tracker') == tmp_path/'bodyreadout'
    assert data_path('pulse') == tmp_path/'bodyreadout-health'
    monkeypatch.setattr(sys, 'platform', 'win32')
    monkeypatch.setenv('LOCALAPPDATA', str(tmp_path))
    assert data_path('pulse') == tmp_path/'BodyReadout/BodyReadout Health'
    monkeypatch.setenv('BODYREADOUT_HEALTH_HOME', str(tmp_path))
    assert data_path('pulse') == tmp_path


def test_private_storage_and_exclusion(tmp_path):
    root = private_dir(tmp_path/'archive')
    marker = root/'lock'
    with os.fdopen(os.open(marker, os.O_CREAT | os.O_RDWR, 0o600), 'r+b') as first:
        lock(first)
        with marker.open('r+b') as second, pytest.raises(BlockingIOError):
            lock(second, wait=False)
    with marker.open('r+b') as second:
        lock(second, wait=False)
    sync_dir(root)
    assert private_file(marker)
    if os.name != 'nt':
        marker.chmod(0o644)
        assert not private_file(marker)
