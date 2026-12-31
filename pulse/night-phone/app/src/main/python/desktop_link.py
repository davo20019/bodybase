"""Private Wi-Fi client for the optional recorder and encrypted backup destination."""

import base64
import hashlib
import http.client
import ipaddress
import json
import os
from contextlib import nullcontext
import re
import secrets
import socket
import ssl
import tempfile
import threading

from bodyreadout import home_delivery
from pulse_insights.platform_io import sync_dir
import phone_archive as archive
import phone_host as host

PORT = 18775
mutex = threading.Lock()


def state_path():
    return host.root.parent / "desktop-link.json"


def save(state):
    path = state_path()
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
        f.write(json.dumps(state).encode())
        f.flush()
        os.fsync(f.fileno())
    os.replace(f.name, path)
    sync_dir(path.parent)


def current():
    return json.loads(state_path().read_bytes())


def status():
    if not state_path().exists():
        return "unpaired"
    state = current()
    if paused():
        return "paused"
    if state.get("transfer_only"):
        return "transfer" if state["seed"] else "transferred"
    if state["seed"]:
        return "import"
    return "linked"


def marker():
    return host.root.parent / "return-paused"


def paused():
    return marker().is_file()


def resume():
    with mutex, host.lock:
        if request(current(), "next")["staged"]:
            raise ValueError("Run cancel-return on the computer first")
        marker().unlink(missing_ok=True)
        sync_dir(host.root.parent)
        return "Phone recording enabled. Retry any queued imports."


def disconnect():
    with mutex:
        if paused():
            raise ValueError("Cancel return first")
        state_path().unlink(missing_ok=True)
        sync_dir(host.root.parent)


class Connection(http.client.HTTPSConnection):
    def __init__(self, peer):
        self.cert = base64.b64decode(peer["cert"], validate=True)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ctx.load_verify_locations(cadata=self.cert)
        super().__init__(peer["ip"], PORT, timeout=45, context=ctx)

    def connect(self):
        raw = socket.create_connection((self.host, self.port), timeout=6)
        try:
            self.sock = self._context.wrap_socket(raw, server_hostname="pulse.local")
            self.sock.settimeout(45)
            if not secrets.compare_digest(self.sock.getpeercert(binary_form=True), self.cert):
                raise ValueError("Different computer")
        except BaseException:
            raw.close()
            self.close()
            raise


def request(peer, action, body=b"", *, target=None, digest=None, progress=None):
    conn = Connection(peer)
    try:
        headers = {
            "Content-Length": str(len(body) if isinstance(body, bytes) else os.fstat(body.fileno()).st_size)
        }
        if digest:
            headers["X-Digest"] = digest
        if "token" in peer:
            headers["X-Phone-Link"] = peer["token"]
        conn.request("POST", "/" + action, body, headers)
        with conn.getresponse() as response:
            if response.status != 200:
                raise ValueError("Request refused")
            size = int(response.getheader("Content-Length", "-1"))
            if target is None:
                if not 0 < size <= home_delivery.MAX_PACKET * 2 + 1024:
                    raise ValueError("Invalid response")
                return json.loads(response.read())
            if not 0 < size <= 64 * 1024**3:
                raise ValueError("Invalid archive size")
            h = hashlib.sha256()
            total = size
            while size:
                data = response.read(min(archive.CHUNK, size))
                if not data:
                    raise ValueError("Incomplete download")
                target.write(data)
                h.update(data)
                size -= len(data)
                if progress:
                    progress("download", (total - size) * 100 // total)
            return h.hexdigest()
    finally:
        conn.close()


def pair(ip, cert, pin):
    with mutex:
        if state_path().exists() or not re.fullmatch("[0-9]{8}", pin):
            raise ValueError("Check link")
        addr = ipaddress.IPv4Address(ip)
        if not any(
            addr in ipaddress.IPv4Network(cidr) for cidr in ("10.0.0.0/8", "192.168.0.0/16", "172.16.0.0/12")
        ):
            raise ValueError("Private Wi-Fi required")
        peer = {"ip": ip, "cert": cert}
        reply = request(peer, "pair", pin.encode())
        if not re.fullmatch("[0-9a-f]{64}", reply["token"]) or type(reply["seed"]) is not bool:
            raise ValueError("Invalid pairing")
        save(dict(peer, token=reply["token"], seed=reply["seed"], transfer_only=reply.get("transfer_only") is True))
        return status()


def migrate(password, progress=None):
    last = None

    def report(stage, percent=-1):
        nonlocal last
        if progress and last != (stage, percent):
            last = stage, percent
            progress(stage, percent)

    with mutex:
        peer = current()
        if not peer["seed"]:
            raise ValueError("No desktop migration pending")
        # The marker moves atomically with the restored files. Retry a lost confirmation without restoring twice.
        marker = host.db.parent / "migration-receipt"
        if not marker.exists() or marker.read_text() != peer.get("pending"):
            with tempfile.TemporaryFile(dir=host.root.parent) as f:
                report("download", 0)
                digest = request(peer, "seed", target=f, progress=report)
                save(dict(peer, pending=digest))
                size = f.tell()
                f.seek(0)
                report("restore", 0)
                host.recover(f.fileno(), password, receipt=digest,
                             progress=lambda offset: report("restore", offset * 100 // size))
        report("confirm")
        digest = marker.read_text()
        if request(peer, "adopt", digest.encode()) != {"adopted": True}:
            raise ValueError("Retry confirmation")
        save(dict(peer, seed=False))
        marker.unlink(missing_ok=True)
        return "Desktop history verified and imported. This phone is primary."


def run(action, password=""):
    if action not in ("sync", "backup", "return"):
        raise ValueError("Unknown transfer")
    with mutex:
        peer = current()
        if peer["seed"] or paused():
            raise ValueError("Check migration and return status")
        delivered = 0
        while True:
            reply = request(peer, "next")
            if reply["staged"]:
                raise ValueError("Return already pending")
            if reply["session"] is None:
                break
            with host.lock:
                receipt = home_delivery.receive(host.db, reply["session"].encode())
            if request(peer, "ack", json.dumps(receipt).encode()) != {"accepted": True}:
                raise ValueError("Retry delivery")
            delivered += 1
            if delivered >= 100:
                raise ValueError("More sessions pending")
        if action == "sync":
            return f"Desktop checked. Workouts received this time · {delivered}"
        if reply["returning"] != (action == "return"):
            raise ValueError("Check the computer's return mode")
        # Close the gap between the final snapshot and its receipt. Unconfirmed writes stay queued.
        with (
            host.lock if action == "return" else nullcontext(),
            tempfile.TemporaryFile(dir=host.root.parent) as f,
        ):
            count = host.backup(f.fileno(), password)
            f.seek(0)
            if archive.verify(f, password, host.root.parent) != count:
                raise ValueError("Incomplete backup")
            f.seek(0)
            digest = hashlib.file_digest(f, "sha256").hexdigest()
            f.seek(0)
            if request(peer, action, f, digest=digest) != {"digest": digest}:
                raise ValueError("No backup receipt")
            if action == "return":
                with marker().open("x") as notice:
                    notice.write(digest[:12])
                    notice.flush()
                    os.fsync(notice.fileno())
                sync_dir(host.root.parent)
                return digest[:12]
            return f"Encrypted backup verified · {count} files"
