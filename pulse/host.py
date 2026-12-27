"""Run both authenticated receivers without a macOS launch agent."""
import argparse
import asyncio
from ipaddress import IPv4Address, IPv4Network
import os
from pathlib import Path
import tempfile

import phone_receiver
import wifi_receiver
from pulse_insights.platform_io import private_dir

LAN = tuple(map(IPv4Network, ('10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16')))


def address(text):
    ip = IPv4Address(text)
    if not any(ip in net for net in LAN):
        raise ValueError('Use the private IPv4 address of this computer')
    return str(ip)


def descriptor(ip, cert):
    return f'bodybase-pair-v1\n{address(ip)}\n{cert}'


def prepare(home, ip):
    address(ip)
    private_dir(home)
    target = home/'address'
    if target.exists():
        if target.read_text().strip() != ip:
            raise ValueError('Address changed. Restore the original LAN address or reconfigure paired devices first.')
    else:
        with target.open('x') as f:
            f.write(ip)
    return wifi_receiver.credentials(home)


def show_code(home, ip, cert):
    import qrcode
    image = qrcode.make(descriptor(ip, cert))
    path = home/'pair-phone.png'
    with tempfile.NamedTemporaryFile(dir=home, delete=False) as f:
        image.save(f, format='PNG')
    os.replace(f.name, path)
    print('Open the pairing image locally and scan it in Pulse Night:', path)
    print('One-time phone code (20 minutes):', phone_receiver.issue(home))


async def serve(home, ip, pem, token):
    async with asyncio.TaskGroup() as group:
        group.create_task(wifi_receiver.serve(ip, pem, token, home=home))
        group.create_task(phone_receiver.run(home))


if __name__ == '__main__':
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--address', help='Private IPv4 address, required on first run')
    parser.add_argument('--pair-phone', action='store_true', help='Generate QR and one-time code')
    args = parser.parse_args()
    home = wifi_receiver.HOME
    try:
        ip = address(args.address or (home/'address').read_text().strip())
        pem, cert, token = prepare(home, ip)
        if args.pair_phone:
            show_code(home, ip, cert)
        else:
            asyncio.run(serve(home, ip, pem, token))
    except (ValueError, FileNotFoundError) as error:
        parser.error(f'Check --address and the receiver folder. {error}')
    except KeyboardInterrupt:
        pass
