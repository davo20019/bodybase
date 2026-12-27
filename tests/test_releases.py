import json
from pathlib import Path
import runpy
from unittest.mock import patch

import pytest
from bodyreadout import updates, __version__


def test_check_is_opt_in_and_sends_no_state(tmp_path,monkeypatch):
    monkeypatch.setenv('BODYREADOUT_HOME',str(tmp_path))
    with patch.object(updates.http.client,'HTTPSConnection') as factory:
        updates.automatic(print)
        assert not factory.called
        client = factory.return_value
        response = client.getresponse.return_value
        response.status = 200
        response.read.return_value = json.dumps(dict(tag_name='v99.0.0')).encode()
        assert updates.RELEASES+'/tag/v99.0.0' in updates.command('on')
        client.request.assert_called_once_with('GET','/repos/davo20019/bodyreadout/releases/latest',
            headers={'User-Agent':'BodyReadout','Accept':'application/vnd.github+json'})
        response.read.return_value = b'{"tag_name":"v99.0.0/../bad"}'
        assert 'Unable' in updates.check()
        response.read.return_value = b'{"tag_name":"v99.0.0","draft":true}'
        assert 'available' not in updates.check()
        response.status = 404
        assert 'No public' in updates.check()
        updates.command('off')
        assert not (tmp_path/'update-checks').exists()


def test_release_version_and_notes():
    root = Path(__file__).resolve().parents[1]
    metadata = runpy.run_path(str(root/'tools/release.py'))['metadata']
    notes = metadata('v'+__version__,root)
    assert all(name in notes for name in ['BodyReadout for Android','BodyReadout for Wear OS','SHA256SUMS','Limitations'])
    for bad in ('v99.1.2','nightly','../other'):
        with pytest.raises(ValueError):
            metadata(bad,root)
