"""Run every standalone JVM check against the assembled apps, using synthetic inputs."""
from pathlib import Path
import os
import hmac
import re
import struct
import subprocess
import sys
import tempfile
import zipfile

pulse = Path(__file__).resolve().parents[1]/'pulse'
sys.path.insert(0, str(pulse))
import host
import workout_live
import night_bridge


def check(folder):
    gradle = Path(os.getenv('GRADLE_USER_HOME', Path.home()/'.gradle'))
    gson = next((gradle/'caches/modules-2/files-2.1/com.google.code.gson/gson/2.11.0').glob('*/gson-2.11.0.jar'))
    paths = [folder, gson, Path(os.environ['ANDROID_HOME'])/'platforms/android-36/android.jar']
    for project in ('wear','night-phone/app'):
        build = pulse/project/'build'
        paths.append(build/'intermediates/javac/release/compileReleaseJavaWithJavac/classes')
        apk, = (build/'outputs/apk/release').glob('*-unsigned.apk')
        with zipfile.ZipFile(apk) as z:
            for name in z.namelist():
                # ML Kit brings in AndroidX startup profiles. Accept only Gradle's compiled output.
                if project == 'night-phone/app' and name in ('assets/dexopt/baseline.prof', 'assets/dexopt/baseline.profm'):
                    kind = 'binary_art_profile_metadata' if name.endswith('.profm') else 'binary_art_profile'
                    profile = build/'intermediates'/kind/'release/compileReleaseArtProfile'/Path(name).name
                    if z.read(name) != profile.read_bytes():
                        raise ValueError('Unexpected Android profile: '+name)
                    continue
                if name.startswith('assets/') and name not in (
                    'assets/notices/flutter_roche_accu_chek_ble-MIT.txt','assets/notices/renpho-escs20m-MIT.txt',
                    'assets/notices/o2ring-s-protocol-MIT.txt'):
                    raise ValueError('Unexpected bundled asset: '+name)
    cp = os.pathsep.join(map(str,paths))
    tests = sorted((pulse/'tests').glob('*.java'))
    if not tests:
        raise RuntimeError('Missing JVM checks')
    # The camera activity is phone-host only, so compile its pure pose logic for the companion checks.
    form = pulse/'night-phone/app/src/host/java/dev/loor/night/FormMotion.java'
    subprocess.run(['javac','-encoding','UTF-8','-cp',cp,'-d',folder,form,*tests],check=True)
    _, cert, _ = host.prepare(folder, '10.0.0.5')
    token = 'a'*64
    (folder/'watch.token').write_text(token)
    stamp = 1800000000000
    for src in tests:
        pkg = re.search(r'package ([^;]+);',src.read_text())[1]
        args, replay = [], b''
        if src.stem == 'ReceiverCodeChecks':
            args = [host.descriptor('10.0.0.5',cert)]
        if src.stem in ('SmartNightChecks','ControlChecks'):
            action = 'wake' if src.stem=='SmartNightChecks' else 'start'
            args = [night_bridge.ticket(folder,action+'/'+'e'*32,stamp).decode().strip()]
        if src.stem == 'EcgChecks':
            args = [str(stamp)]
            for path in ("cuff-v1/ecg","cuff-v1/test","investigate-v1/prepare","investigate-v1/finish","investigate-v1/cancel"):
                payload = f"{path}/{'b'*32}/{stamp}"
                args.append("workoutpulse://"+payload+"/"+hmac.digest(token.encode(),payload.encode(),"sha256").hex())
        if src.stem == 'WorkoutChecks':
            args = [workout_live.ticket(token,a,'e'*32,stamp) for a in ('start','stop')]
        if src.stem == 'SmartNightChecks':
            replay = b''.join(struct.pack(">qfff",3960000+i*100,float(i%2),0,9.8) for i in range(80))
        subprocess.run(['java','-ea','-cp',cp,pkg+'.'+src.stem,*args],input=replay,timeout=25,check=True)
    print(len(tests),'JVM checks passed')


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as temp:
        check(Path(temp))
