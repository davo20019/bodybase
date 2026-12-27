"""Read-only BodyReadout workout detection and phone relay. No equipment APIs."""
import asyncio
import hashlib
import hmac
import http.client
import json
import os
import re
import secrets
import tempfile
import time
from pathlib import Path


def live():
    # Fixed loopback destination. Do not follow redirects or use system proxies.
    conn = http.client.HTTPConnection('127.0.0.1', 8770, timeout=2)
    try:
        conn.request('GET', '/state')
        response = conn.getresponse()
        if response.status != 200:
            raise ValueError
        data = response.read(2_000_001)
        if len(data) > 2_000_000:
            raise ValueError
        state = json.loads(data)
        if not isinstance(state, dict) or 'live' not in state:
            raise ValueError
        return state['live'] is not None
    finally:
        conn.close()


def ticket(token, action, key, stamp):
    if action not in ('start','stop') or not re.fullmatch('[0-9a-f]{32}', key):
        raise ValueError
    body = f'workout-v1/{action}/{key}/{stamp}'
    tag = hmac.new(token.encode('ascii'), body.encode('ascii'), hashlib.sha256).hexdigest()
    return f'workoutpulse://{body}/{tag}'


def publish(home, at, bpm):
    data = dict(kind='live-pulse-v1', at=at, bpm=bpm)
    tmp = None
    try:
        with tempfile.NamedTemporaryFile(dir=home, prefix='.pulse-', delete=False) as f:
            tmp = Path(f.name)
            f.write(json.dumps(data, separators=(',',':')).encode('ascii'))
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, home/'live-pulse.json')
    finally:
        if tmp is not None:
            tmp.unlink(missing_ok=True)


class Workout:
    """One logical workout including short breaks. Only a watch ACK proves contact."""
    def __init__(self, home, token):
        self.home, self.token = home, token
        self.changed = asyncio.Event()
        self.subscriber = False
        self.key = None
        self.pending = []
        self.last_live = None
        self.sent = None
        self.received = False
        self.failed = False
        self.active = False
        self.last_at = 0
        self.lock = asyncio.Lock()

    def queue(self, action, key):
        self.pending.append((action,key))
        self.changed.set()

    def finish(self):
        self.active = False
        self.pending.clear()
        if self.sent is not None:
            self.queue('stop',self.key)

    def update(self, running, now):
        if running:
            self.last_live = now
            if not self.active:
                self.key = secrets.token_hex(16)
                self.active = True
                self.failed = self.received = False
                self.sent = None
                # A late stop is safe only for the old ID.
                self.pending = [p for p in self.pending if p[0]=='stop'][-1:]
                self.queue('start', self.key)
        if not self.active:
            return
        # A phone coming home during cooldown must not start a missed workout.
        if not running and self.sent is None:
            self.pending = [p for p in self.pending if p[0]!='start']
            self.active = False
        elif now - self.last_live >= 120:
            self.finish()
        elif not self.failed and self.sent is not None and not self.received and now-self.sent >= 50:
            self.failure()

    def failure(self):
        if not self.active or self.received or self.failed:
            return
        self.failed = True
        self.pending.clear()
        self.queue('notice',self.key)
        self.queue('stop',self.key)

    async def monitor(self):
        while True:
            try:
                running = await asyncio.wait_for(asyncio.to_thread(live), 3)
            except (OSError, ValueError, http.client.HTTPException, RecursionError):
                running = None
            self.update(running, time.monotonic())
            await asyncio.sleep(3)

    async def relay(self, reader, writer):
        if self.subscriber:
            return
        self.subscriber = True
        try:
            writer.write(b'\x01')
            while True:
                self.changed.clear()
                item = self.pending[0] if self.pending else None
                message = 'ping'
                if item:
                    action, key = item
                    if action == 'start' and self.sent is None:
                        self.sent = time.monotonic()
                    message = ('notice/'+key if action=='notice' else
                               ticket(self.token, action, key, time.time_ns()//1000000))
                writer.write((message+'\n').encode('ascii'))
                await asyncio.wait_for(writer.drain(), 5)
                reply = await asyncio.wait_for(reader.readline(), 15)
                if reply not in (b'ok\n', b'failed\n'):
                    return
                if item and self.pending and self.pending[0]==item:
                    self.pending.pop(0)
                    if action=='start' and reply==b'failed\n':
                        self.failure()
                if not self.pending:
                    try:
                        await asyncio.wait_for(self.changed.wait(), 30)
                    except asyncio.TimeoutError:
                        pass
        finally:
            self.subscriber = False

    async def sample(self, line, now):
        match = re.fullmatch(rb'W ([0-9a-f]{32}) (0|[0-9]{13}) ([0-9]{1,3})\n', line)
        if not match:
            raise ValueError
        key = match[1].decode('ascii')
        at, bpm = int(match[2]), int(match[3])
        async with self.lock:
            if not self.active or self.failed or key != self.key or self.sent is None:
                return b'\x04'  # end only this automatic workout, even if the Pixel has gone away
            if at==0 and bpm==0:
                return b'\x01'  # keepalive, never a measurement
            if not 1 <= bpm <= 300 or not now-5000 <= at <= now+2000:
                raise ValueError
            if at > self.last_at:
                await asyncio.to_thread(publish, self.home, at, bpm)
                self.last_at = at
                self.received = True
            return b'\x01'
