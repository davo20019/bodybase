"""Install only this app, to one explicitly selected local Wear OS device."""
import ipaddress
from pathlib import Path
import shutil
import socket
import subprocess

APK = Path(__file__).resolve().parent / "BodyReadoutWatch.apk"
APP = 'dev.loor.pulse'
LAN = [ipaddress.ip_network(x) for x in ('10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16')]


def address(value, default_ip=None):
    host, sep, port = value.strip().rpartition(':')
    if not sep and default_ip:
        host = default_ip
    ip = ipaddress.IPv4Address(host)
    if not any(ip in net for net in LAN) or not port.isdecimal() or not 0 < int(port) < 65536:
        raise ValueError("Enter the watch's local Wi-Fi address and port, such as 192.168.1.20:37123.")
    if default_ip and str(ip) != default_ip:
        raise ValueError('The watch address changed. Start again on a stable network.')
    return f'{ip}:{int(port)}'


def adb(*args, timeout=25):
    return subprocess.run(['adb', *args], check=True, text=True, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                          timeout=timeout).stdout.strip()


def install(target):
    def watch(*args, **kw):
        return adb('-s', target, *args, **kw)

    if 'feature:android.hardware.type.watch' not in watch('shell', 'pm', 'list', 'features').splitlines():
        raise ValueError('Selected device is not a watch. Stopping.')
    model = watch('shell', 'getprop', 'ro.product.model')
    if int(watch('shell', 'getprop', 'ro.build.version.sdk')) < 33:
        raise ValueError('The watch requires Android API 33 or newer.')
    if input(f'Install BodyReadout on {model!r} at {target}? [y/N] ').lower() != 'y':
        print('Cancelled.')
        return
    result = watch('install', '-r', str(APK), timeout=90)
    if 'Success' not in result:
        raise RuntimeError(result)
    print('Installed. Bluetooth live pulse is available on the watch.')
    if input('Pair Wi-Fi and recording with this computer? [Y/n] ').strip().lower()!='n':
        pair_wifi(target)
    if input("Allow this app to keep running with the screen off? Uses more power. [y/N] ").strip().lower()=='y':
        print(watch('shell','cmd','deviceidle','whitelist','+'+APP))


def pair_wifi(target):
    from wifi_receiver import credentials, provision, HOME
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.connect((target.split(':')[0], 9))
        host=sock.getsockname()[0]
    _,cert,token=credentials(HOME)
    provision(target,host,cert,token)
    print('Run python host.py if the receivers are not already running. Use Wi-Fi on the watch.')


def main():
    if not APK.exists() or not shutil.which("adb"):
        raise RuntimeError("BodyReadoutWatch.apk or Android platform tools missing.")
    print('BodyReadout    /    Computer to watch installation\n')
    print('Connect both to the same trusted home Wi-Fi. Leave the Pixel paired normally.')
    print('Watch → Settings → About watch → Software information → tap Software version 5 times.')
    print('In Settings → Developer options, enable ADB debugging and Wireless debugging.')
    print('Choose Pair new device. Keep that screen open. Enter the pairing code only here.')
    pair = input('Pairing IP:port (Return if already paired with this computer): ').strip()
    host = None
    if pair:
        pair = address(pair)
        host = pair.split(':')[0]
        # adb prompts on the terminal itself. Never put the code in command history.
        subprocess.run(['adb', 'pair', pair], check=True, timeout=120)
    print('Return to the main Wireless debugging screen. The connection port is different.')
    target = address(input('Connection IP:port (or just the new port if you paired above): '), host)
    print(adb('connect', target))
    try:
        if adb('-s', target, 'get-state') != 'device':
            raise RuntimeError("Watch unavailable. Check the connection port and retry.")
        if input("Only refresh the Wi-Fi pairing for an installed app? [y/N] ").lower()=='y':
            pair_wifi(target)
        else:
            install(target)
    finally:
        adb('disconnect', target)


if __name__ == '__main__':
    try:
        main()
    except (KeyboardInterrupt, EOFError):
        print('Stopped.')
    except (ValueError, RuntimeError, OSError, subprocess.SubprocessError) as e:
        print('Setup stopped.', e)
    finally:
        print('Turn off Wireless debugging and ADB debugging on the watch when finished.')
