"""Fail closed on private paths or suspect content in the index or a commit history.

Run from the root. Never display the contents of a finding. Manual review still
matters, especially for plausible values copied into code or documentation.
"""
from pathlib import PurePosixPath
import hashlib
import json
import re
import subprocess
import sys


def git(*args, data=None):
    return subprocess.check_output(['git', *args], input=data)


# Explicitly reviewed third-party assets and public example routes only.
PINNED = {
    'pulse/gradle/wrapper/gradle-wrapper.jar': '61285a659d17295f1de7c53e24fdf13ad755c379',
    'src/bodyreadout/routes/acadia.json': '0d8133ecf0e924e4f712270b371b0d841a4ae37e',
    'src/bodyreadout/routes/blue-ridge.json': 'ab3bc268b6b3c45756cd0a26d07441d552401187',
    'src/bodyreadout/routes/grand-canyon.json': '2d2cc082926bc3945ad83301eb8ab176f3ec66ff',
    # Atkinson Hyperlegible Next, SIL Open Font License. See pulse/brand/FONT-LICENSE.txt.
    'pulse/brand/res/font/atkinson_regular.ttf': 'bb54ac7fed7c5f2d060a83b5e492fd73d4dda826',
    'pulse/brand/res/font/atkinson_semibold.ttf': '1a569752d119dbb7ab9fc30d23bd53fc2c097d40',
    # Ten seconds of plain black, made with ffmpeg. No camera, no sound.
    'src/bodyreadout/static/still.mp4': '604531eb19045d2b531a77c9234b9239665d3a78',
    'src/bodyreadout/static/maplibre-gl.js': 'eb76da6a7e782d558e7f88b20c4e8c9ed2f75233',
    'src/bodyreadout/static/maplibre-gl.css': 'aa4f4650fdf926d084d170399123c2de9244bf53',
}
PUBLIC = {
    'CONTRIBUTING.md', 'SECURITY.md', '.github/pull_request_template.md',
    '.github/ISSUE_TEMPLATE/bug_report.md', '.github/ISSUE_TEMPLATE/feature_request.md',
    ".github/workflows/release.yml", "CHANGELOG.md",
    ".github/workflows/ci.yml", ".github/dependabot.yml",
    '.gitignore', 'LICENSE', 'pyproject.toml', 'README.md', 'pulse/README.md',
    'pulse/BUILD.md', 'pulse/ecg-research/README.md', 'pulse/requirements.txt',
    'pulse/third_party/renpho/LICENSE', 'pulse/ecg-research/LICENSE',
    'pulse/gradlew', 'pulse/gradle/wrapper/gradle-wrapper.properties',
    'pulse/night-phone/gradle.properties', 'src/bodyreadout/static/maplibre-gl.LICENSE.txt',
    'pulse/night-phone/app/src/main/assets/notices/flutter_roche_accu_chek_ble-MIT.txt',
    'pulse/night-phone/app/src/main/assets/notices/renpho-escs20m-MIT.txt',
    'pulse/night-phone/app/src/main/assets/notices/o2ring-s-protocol-MIT.txt',
    'pulse/brand/FONT-LICENSE.txt', 'pulse/morning.html', 'pulse/review.html',
    *(f'integrations/aidaemon-meals/{name}' for name in
      ('README.md', 'Cargo.toml', 'ci/Cargo.toml', 'src/main.rs', 'install.py', 'verify.py')),
    *(f'src/bodyreadout/static/{name}.html' for name in ('devices','history','routes','strength','tv')),
}
AIR11 = 'pulse/night-phone/app/src/main/java/dev/loor/night/Air11.java'
GROUP = 'a5f6ed3cab1c9d28a1e9a3697cf26421' \
        '0e2ace36b90395860a6fcbd06bb7babc'
SENSITIVE = re.compile(
    rb'-----BEGIN [A-Z ]*PRIVATE KEY-----|/Users/[a-zA-Z0-9_.-]+/|\b(?:[a-fA-F0-9]{64}|[A-Za-z0-9+/]{160,}={0,2})\b'
    rb'|\b(?:gh[pousr]_[a-zA-Z0-9]{30,}|github_pat_[a-zA-Z0-9_]{30,}|sk-[a-zA-Z0-9_-]{32,})'
    rb'|[\w.+-]+@(?:gmail|icloud|outlook|hotmail)\.com'
    rb'|\x00', re.I)


MANIFEST = re.compile(r'src/bodyreadout/device_sdk/integrations/([a-z][a-z0-9_]{0,39})/manifest\.json')


def public_manifest(data, key):
    # Check the actual staged/history blob, independently of the working tree and build.
    if len(data)>4096:
        return False
    try:
        obj=json.loads(data)
    except (ValueError, RecursionError):
        return False
    required={'version','id','name','profile','service','characteristic'}
    optional={'aliases','prefixes','extra','custom','simulator_only'}
    if not isinstance(obj,dict) or not required<=obj.keys()<=required|optional:
        return False
    if obj['id']!=key or obj['version']!=1:
        return False
    for name in ('aliases','prefixes'):
        values=obj.pop(name,[])
        if not isinstance(values,list) or len(values)>16 or not all(isinstance(v,str) and len(v)<=64 for v in values):
            return False
    for name in ('custom','simulator_only'):
        if type(obj.pop(name,False)) is not bool:
            return False
    obj.pop('version')
    return all(isinstance(v,str) and len(v)<=64 for v in obj.values())


def allowed(path):
    p = PurePosixPath(path)
    if path in PUBLIC:
        return True
    if p.parts[0] not in {'src', 'tests', 'tools', 'pulse', 'packaging'} or 'assets' in p.parts:
        return False
    if any(x.lower() in {'private','design','drafts','plans','docs','notes','.local','exports',
                         'reports','sessions','backups','recordings','captures'} for x in p.parts):
        return False
    if MANIFEST.fullmatch(path):
        return True
    return p.suffix in {'.py','.java','.xml','.swift','.gradle','.sh','.command','.js','.css'}


def entries(history):
    if not history:
        yield git('ls-files','--stage','-z')
    else:
        for commit in git('rev-list',history,'--').splitlines():
            yield git('ls-tree','-r','-z',commit)


def inspect(history=None):
    findings=set()
    if not history:
        findings.update(filter(bool,git('ls-files','-ci','--exclude-standard','-z').decode().split('\0')))
    blobs={}
    for tree in entries(history):
        for row in filter(bool,tree.split(b'\0')):
            meta, name = row.split(b'\t',1)
            path=name.decode()
            if history:
                # The package's name before the rename. The same rules apply.
                path=path.replace('src/workout_tracker/','src/bodyreadout/',1)
            mode, second, third = meta.decode().split()
            oid=third if history else second
            if mode not in ('100644','100755'):
                findings.add(path)
            elif path in PINNED:
                if oid!=PINNED[path]:
                    findings.add(path)
            elif not allowed(path):
                findings.add(path)
            else:
                blobs.setdefault(oid,set()).add(path)
    if blobs:
        content=git('cat-file','--batch',data=''.join(oid+'\n' for oid in blobs).encode())
        off=0
        for oid,paths in blobs.items():
            end=content.index(b'\n',off)
            ident,kind,length=content[off:end].decode().split()
            if kind!='blob' or ident!=oid:
                raise ValueError('Invalid staged object')
            off=end+1+int(length)+1
            data=content[end+1:off-1]
            if paths=={'pulse/BUILD.md'}:
                # Public classifier checksum documented for reproducibility.
                data=data.replace(b'10c95ea3eb9a7bb4cb8bddf6feb02325'
                                  b'0381008177ac162ce169694d05c317de', b'')
            if paths=={AIR11}:
                # The public 2048-bit group of RFC 5054, and only that number.
                data=re.sub(rb'"([0-9A-F]{512})"', lambda m: b'""'
                            if hashlib.sha256(m[1]).hexdigest()==GROUP else m[0], data)
            for path in paths:
                match=MANIFEST.fullmatch(path)
                if match and not public_manifest(data,match[1]):
                    findings.add(path)
            if SENSITIVE.search(data):
                findings.update(paths)
    return sorted(findings)


if __name__=='__main__':
    if len(sys.argv)>2 or (len(sys.argv)==2 and sys.argv[1].startswith('-')):
        raise SystemExit('Usage: check_pulse_sources.py [revision]')
    hits=inspect(sys.argv[1] if len(sys.argv)==2 else None)
    if hits:
        raise SystemExit('Review these files before publication:\n'+'\n'.join(map(repr,hits)))
    print('Source and asset checks passed. Review the diff manually for personal information.')
