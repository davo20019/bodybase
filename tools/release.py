"""Build portable release files from a checked Git commit, never the working directory."""
import argparse
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import tomllib
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def metadata(tag, root):
    version = tomllib.loads((root/'pyproject.toml').read_text())['project']['version']
    if not re.fullmatch(r'v\d+\.\d+\.\d+', tag) or tag != 'v'+version:
        raise ValueError('Tag must match the BodyReadout package version')
    if f'__version__ = "{version}"' not in (root/'src/bodyreadout/__init__.py').read_text():
        raise ValueError('Tracker version mismatch')
    lines = [f'# BodyReadout {version}', '', '## Included versions', '', f'- Tracker and host {version}']
    for name,module in [('BodyReadout for Android','night-phone/app'),('BodyReadout for Wear OS','wear')]:
        gradle = (root/'pulse'/module/'build.gradle').read_text()
        app = re.search(r"versionName '([0-9.]+)'",gradle)[1]
        code = re.search(r'versionCode (\d+)',gradle)[1]
        lines.append(f'- {name} {app} (Android build {code})')
    changes = (root/'CHANGELOG.md').read_text(encoding='utf-8').split('## '+version+'\n',1)
    if len(changes)!=2:
        raise ValueError('Add changelog entry for this version')
    lines.extend(['',changes[1].split('\n## ',1)[0].strip(),'',
                  '## Install', '',
                  'Verify SHA256SUMS. Extract the portable ZIP and follow README.md. '
                  'The wheel installs the Python packages only. Use the signed community APKs '
                  'for Android and Wear OS. See pulse/BUILD.md for pairing and optional features.',
                  '', '## Limitations', '',
                  'Linux and Windows support is experimental. Native launchers require macOS. '
                  'The APKs exclude Samsung SDKs and the YAMNet model. '
                  'Developer-signed apps cannot be upgraded with these APKs. '
                  'Preserve your data before changing signing identities.'])
    return '\n'.join(lines)+'\n'


def package(tag, output):
    subprocess.run([sys.executable,'tools/check_pulse_sources.py','HEAD^!'],cwd=ROOT,check=True)
    if not re.fullmatch(r'v\d+\.\d+\.\d+', tag):
        raise ValueError('Invalid release tag')
    output = output.resolve()
    output.mkdir(parents=True,exist_ok=False)
    name = 'bodyreadout-'+tag
    archive = output/(name+'.zip')
    subprocess.run(['git','archive','--format=zip','--prefix='+name+'/', '-o',archive,'HEAD'],cwd=ROOT,check=True)
    with tempfile.TemporaryDirectory() as tmp:
        with zipfile.ZipFile(archive) as bundle:
            bundle.extractall(tmp)
        root = Path(tmp)/name
        notes = metadata(tag,root)
        subprocess.run([sys.executable,'-m','build','--wheel','--outdir',output],cwd=root,check=True)
    wheel, = output.glob('*.whl')
    if not wheel.name.startswith('bodyreadout-'+tag[1:]+'-'):
        raise ValueError('Unexpected wheel')
    (output/'RELEASE.md').write_text(notes,encoding='utf-8')


if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('tag')
    parser.add_argument('output',type=Path)
    args = parser.parse_args()
    package(args.tag,args.output)
