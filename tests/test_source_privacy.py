"""Exercise the staging rules in an isolated repository with invented strings."""
from pathlib import Path
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]


def test_private_files_never_pass_staging(tmp_path):
    def git(*args):
        return subprocess.check_output(['git', *args], cwd=tmp_path)

    def check():
        return subprocess.run([sys.executable, ROOT/'tools/check_pulse_sources.py'],
                              cwd=tmp_path, capture_output=True, text=True)

    git('init','-q')
    (tmp_path/'.gitignore').write_bytes((ROOT/'.gitignore').read_bytes())
    (tmp_path/'README.md').write_text('Public setup guide')
    git('add','.gitignore','README.md')
    assert check().returncode == 0
    manifest = Path("src/bodyreadout/device_sdk/integrations/bike/manifest.json")
    (tmp_path/manifest).parent.mkdir(parents=True)
    (tmp_path/manifest).write_bytes((ROOT/manifest).read_bytes())
    git("add", str(manifest))
    assert check().returncode == 0
    (tmp_path/manifest).write_text('{"measurements":[]}')
    git("add", str(manifest))
    assert check().returncode != 0
    private = ['AGENTS.md','CLAUDE.md','.local/assistant-instructions.md','design/notes.md',
               'docs/README.md','design.docx','tests/fixtures/ride.jsonl','tests/private.sqlite',
               'pulse/night-phone/app/src/main/assets/mac.txt','reports/latest.html',
               'pulse/wear/libs/provider.aar','pulse/private/demo.py','audio/sample.wav']
    for name in private:
        p=tmp_path/name
        p.parent.mkdir(exist_ok=True,parents=True)
        p.write_text('Invented fixture')
        assert git('check-ignore',name).strip() == name.encode()
    git('add','-f',*private)
    (tmp_path/'src/demo.py').write_text('token = "ghp_' + 'z'*35 + '"')
    git('add','src/demo.py')
    result=check()
    assert result.returncode != 0
    assert all(name in result.stderr for name in private+['src/demo.py'])
    assert 'z'*35 not in result.stderr
