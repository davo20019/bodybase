"""BodyReadout receiver. Authenticated local TLS, latest automatic workout pulse only."""
from pulse_insights.platform_io import sync_dir
import argparse
import json
import hashlib
import uuid
import asyncio
import base64
import datetime as dt
import ipaddress
from pathlib import Path
import os
import secrets
import socket
import ssl
import archive
from workout_live import Workout
from oxygen_data import store_spot
import zlib
import time

from pulse_insights.platform_io import data_path, private_dir

HOME = data_path('pulse')
PORT = 18772


def _identity():
    import sys
    if hasattr(sys, "getandroidapilevel"):
        from mobile_io import Platform
        return str(Platform.identity()).encode("ascii")
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization as ser
    from cryptography.hazmat.primitives.asymmetric import ec
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, 'pulse.local')])
    now = dt.datetime.now(dt.timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(x509.random_serial_number()).not_valid_before(now-dt.timedelta(days=1))
            .not_valid_after(now+dt.timedelta(days=730))
            .add_extension(x509.SubjectAlternativeName([x509.DNSName('pulse.local')]),False)
            .sign(key,hashes.SHA256()))
    return (cert.public_bytes(ser.Encoding.PEM) +
            key.private_bytes(ser.Encoding.PEM,ser.PrivateFormat.PKCS8,ser.NoEncryption()))


def credentials(home):
    private_dir(home)
    pem = home / 'receiver.pem'
    secret = home / 'watch.token'
    if not pem.exists():
        identity = _identity()
        with os.fdopen(os.open(pem,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'wb') as f:
            f.write(identity)
    if not secret.exists():
        with os.fdopen(os.open(secret,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'w') as f:
            f.write(secrets.token_hex(32))
    end = "-----END CERTIFICATE-----"
    public = ssl.PEM_cert_to_DER_cert(pem.read_text().split(end)[0] + end)
    return pem,base64.b64encode(public).decode(),secret.read_text().strip()


def provision(target, host, cert, token):
    from install_watch import adb
    def cmd(*args):
        return adb('-s',target,*args)
    if 'feature:android.hardware.type.watch' not in cmd('shell','pm','list','features').splitlines():
        raise ValueError('Target is not a watch')
    with socket.socket() as listener:
        listener.bind(('127.0.0.1',0))
        listener.listen(1)
        listener.settimeout(20)
        port = int(cmd('reverse','tcp:0',f'tcp:{listener.getsockname()[1]}'))
        try:
            cmd('shell','am','start','-n','dev.loor.pulse/.SetupActivity','--ei','port',str(port))
            with listener.accept()[0] as conn:
                conn.settimeout(8)
                conn.sendall(f'{host}\n{cert}\n{token}\n'.encode('ascii'))
                if conn.recv(1)!=b'\x01':
                    raise RuntimeError('Watch rejected the Wi-Fi setup')
            print("Watch paired with the private receiver.")
        finally:
            cmd('reverse','--remove',f'tcp:{port}')
    (HOME/'address').write_text(host)


class Check:
    def __init__(self):
        self.started = self.last = self.last_good = None
        self.count = self.usable = self.gap = self.missing = self.first_event = self.minute = 0
        self.passed = False

    def update(self, t, screen, events, bpm):
        if self.passed:
            return
        if screen != 1:
            if self.started is not None:
                print(f"Screen left OFF after {t-self.started:.0f}s. Restarting the interval.")
                self.__init__()
            return
        if self.started is not None and (t-self.last>5 or t-self.last_good>5):
            print(f"Restart at {time.strftime('%H:%M:%S')} after {t-self.last:.2f}s packet gap, {t-self.last_good:.2f}s signal gap")
            self.__init__()
        if self.started is None:
            if not bpm:
                return
            self.started = self.last = self.last_good = t
            self.first_event = events
            print("Display OFF. Timing started", time.strftime("%H:%M:%S"))
        self.count += 1
        self.usable += int(bpm > 0)
        self.gap = max(self.gap,t-self.last)
        self.last = t
        self.missing = max(self.missing,t-self.last_good)
        if bpm:
            self.last_good=t
        seconds = t-self.started
        if seconds >= (self.minute+1)*60:
            self.minute += 1
            print(f"{seconds:.1f}s OFF, {self.count} packets, {self.usable} with signal, "
                  f"{events-self.first_event} sensor updates, max gap {self.gap:.2f}s, "
                  f"max signal gap {self.missing:.2f}s")
        if seconds >= 600:
            self.passed=True
            print("10-minute interval complete", time.strftime("%H:%M:%S"))


def already_stored(home, line):
    # Authenticated receipt probe for a single watch lab part after a lost ACK.
    cmd, sid, checksum = line.decode('ascii').split()
    if cmd != 'Q' or str(uuid.UUID(sid)) != sid or len(checksum) != 64:
        raise ValueError
    folder = home / 'sessions' / sid
    target = folder / '0000000.gz'
    if folder.is_symlink() or target.is_symlink() or not target.is_file():
        return False
    blob = target.read_bytes()
    if not secrets.compare_digest(hashlib.sha256(blob).hexdigest(), checksum):
        return False
    meta,_ = archive.decode(blob)
    if meta['session'] != sid or meta['part'] != 0 or not meta.get('final') or meta['mode'] != 'research':
        return False
    sync_dir(folder)
    return True


async def serve(host, pem, token, consume=None, check=None, home=HOME, port=PORT, *, ready=None, monitor_workouts=True, watch_event=None, sleep_event=None, strength_event=None, workout_display=None, day_pulse=None, phone_links=None):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version=ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(pem)
    # Only mutually capable peers add a bounded display frame to workout receipts.
    if ssl.HAS_ALPN:
        protocols = ["bodyreadout-workout-v2"] if workout_display else []
        ctx.set_alpn_protocols(protocols + ["bodyreadout-night-v1"])
    workout = Workout(home, token)
    def notify(event):
        if watch_event is not None:
            try:
                watch_event(event)
            except Exception:
                # A status or refresh failure must not interrupt a recording or its receipt.
                pass

    async def handle(reader, writer):
        receipt = "bluetooth_synced" if phone_links and writer.get_extra_info("sockname")[0]=="127.0.0.1" else "synced"
        authenticated = False
        try:
            supplied = await asyncio.wait_for(reader.readline(), 5)
            if supplied.startswith(b'RELAY '):
                phone = (home/'phone.token').read_bytes().strip()
                if len(phone)==64 and secrets.compare_digest(supplied,b'RELAY '+phone+b'\n'):
                    await workout.relay(reader, writer)
                return
            if not secrets.compare_digest(supplied,token.encode()+b'\n'):
                return
            display = workout_display and writer.get_extra_info("ssl_object").selected_alpn_protocol() == "bodyreadout-workout-v2"
            authenticated = True
            notify('connected')
            print('Watch authenticated', time.strftime('%H:%M:%S'))
            # A negotiated workout socket uses the receiver clock for live samples.
            # Keep the original one-byte handshake for all other watch sessions.
            clock = (time.time_ns() // 1_000_000).to_bytes(8, "big") if display else b""
            writer.write(b'\x01' + clock)
            await writer.drain()
            last_screen = last_time = best_offset = None
            while True:
                line = await asyncio.wait_for(reader.readline(),35)
                if not line:
                    break
                if line.startswith(b'D '):
                    if day_pulse is None or not line.endswith(b'\n'):
                        return
                    size=int(line[2:])
                    if not 1<=size<=27000:
                        return
                    packet=await asyncio.wait_for(reader.readexactly(size),5)
                    if await asyncio.to_thread(day_pulse,packet.decode('ascii')):
                        notify(receipt)
                        writer.write(b'{"saved":true}\n')
                        await writer.drain()
                    return
                if line.startswith(b'R '):
                    if strength_event is None or not line.endswith(b'\n'):
                        return
                    request = line[2:-1].decode('ascii')
                    result = await asyncio.to_thread(strength_event, request)
                    writer.write(json.dumps(result, allow_nan=False).encode('ascii') + b'\n')
                    await writer.drain()
                    return
                if line.startswith(b'N '):
                    # Only live, authenticated control messages. Stored recordings never start audio.
                    _,verb,sid,stamp=line.decode('ascii').split()
                    if (verb not in ('start','renew','stop') or str(uuid.UUID(sid))!=sid
                            or abs(time.time_ns()//1000000-int(stamp))>30000):
                        break
                    enabled=sleep_event is not None and sleep_event(verb,sid)
                    writer.write(bytes([5 if enabled else 6]))
                    await writer.drain()
                    return
                if line.startswith(b'W '):
                    reply = await workout.sample(line, time.time_ns()//1000000)
                    if display and reply == b'\x01':
                        try:
                            payload = workout_display(line.split()[1].decode('ascii')).encode('ascii')
                            if 0 < len(payload) <= 96:
                                reply += bytes([7, len(payload)]) + payload
                        except Exception:
                            pass  # Failure to display must never interrupt heart rate delivery.
                    writer.write(reply)
                    await writer.drain()
                    if reply==b'\x04': return
                    continue
                if line.startswith(b'Q '):
                    found = await asyncio.to_thread(already_stored,home,line)
                    if found:
                        notify(receipt)
                    writer.write(bytes([2 if found else 3]))
                    await writer.drain()
                    continue
                if line.startswith(b'O '):
                    size=int(line[2:])
                    if not 0<size<=256:break
                    body=await asyncio.wait_for(reader.readexactly(size),5)
                    await asyncio.to_thread(store_spot,home,body)
                    notify(receipt)
                    writer.write(b'\x02')
                    await writer.drain()
                    continue
                if line.startswith((b'B ', b'P ')):
                    compact = line.startswith(b'P ')
                    if compact and (not ssl.HAS_ALPN or
                            writer.get_extra_info("ssl_object").selected_alpn_protocol() != "bodyreadout-night-v1"):
                        break
                    size=int(line[2:])
                    if not 0 < size < 800000:
                        break
                    block=await asyncio.wait_for(reader.readexactly(size),60)
                    stored = await asyncio.to_thread(archive.store_compact if compact else archive.store,home,block)
                    notify(receipt)
                    if stored and stored['mode'] == 'night' and stored.get('final') is True:
                        notify('night_final')
                    writer.write(b'\x02')
                    await writer.drain()
                    continue
                tick, screen, events, bpm = map(int,line.split())
                if not 0 <= bpm <= 65535 or (last_time is not None and tick <= last_time):
                    break
                last_time=tick
                now=time.monotonic()
                if last_screen != screen:
                    last_screen=screen
                    print('Display', {1:'OFF',2:'ON',3:'DOZE',4:'DOZE_SUSPEND'}.get(screen,screen))
                # On this socket measure excess delay relative to the fastest packet.
                # Never forward a delayed burst as fresh, or use archive samples for live pulse.
                offset=now-tick/1000
                best_offset=offset if best_offset is None else min(best_offset,offset)
                if consume:
                    consume((bpm or None) if offset-best_offset<3 else None)
                if check:
                    check.update(now,screen,events,bpm)
                writer.write(b'\x01')
                await writer.drain()
        except (ValueError, OSError, asyncio.TimeoutError, asyncio.IncompleteReadError, KeyError, zlib.error, TypeError) as error:
            print("Receiver connection closed",type(error).__name__)
        finally:
            writer.close()
            if authenticated:
                notify('disconnected')
            if 'last_screen' in locals():
                print('Watch disconnected', time.strftime('%H:%M:%S'))
    server = await asyncio.start_server(handle,host,port,ssl=ctx,ssl_handshake_timeout=5,limit=256)
    if phone_links is not None:
        phone_links.attach(server, handle, ctx)
    if ready:
        ready(workout)
    if not monitor_workouts:
        try:
            async with server:
                await server.serve_forever()
        finally:
            if phone_links is not None:
                await phone_links.bind("")
        return
    print("Listening for BodyReadout on this Mac. Press Ctrl-C to stop.")
    monitor = asyncio.create_task(workout.monitor())
    try:
        async with server:
            await server.serve_forever()
    finally:
        monitor.cancel()
        await asyncio.gather(monitor, return_exceptions=True)


if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--host')
    p.add_argument('--pair')
    p.add_argument('--check',action='store_true')
    args=p.parse_args()
    host = args.host or (HOME/'address').read_text().strip()
    if not ipaddress.IPv4Address(host).is_private:
        p.error("Use a private address on the home network")
    pem,cert,token=credentials(HOME)
    if args.pair:
        provision(args.pair,host,cert,token)
    try:
        asyncio.run(serve(host,pem,token,check=Check() if args.check else None))
    except KeyboardInterrupt:
        pass
