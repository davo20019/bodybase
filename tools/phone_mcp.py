"""Local stdio bridge. Run with --pair once per temporary phone session."""
import argparse
import contextlib
import getpass
import hashlib
import http.client
import ipaddress
import json
import os
import queue
import re
import secrets
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path


# Keep setup responsive. Reports can take much longer than the initial TLS
# handshake, particularly when Android has put the phone to sleep.
CONNECT_TIMEOUT = 5
DISCOVERY_TIMEOUT = 4
REPORT_TIMEOUT = 45
RETRY_DELAY = 0.75


class PhoneUnavailable(Exception):
    """Safe to surface over MCP. Never include the transport error or request."""


class ResponseTimeout(TimeoutError):
    """The request was sent, but the response stalled."""


# A process-local backoff avoids rescanning per tool when Bluetooth is off.
_radio_retry = 0.0
last_transport = None


def radio_helper():
    if sys.platform == "darwin" and getattr(sys, "frozen", False):
        return Path(os.environ["RESOURCEPATH"]).parent / "Helpers" / "BodyReadoutRadio"


@contextlib.contextmanager
def radio_pipe(helper):
    parent, child = socket.socketpair()
    with parent:
        with child:
            process = subprocess.Popen([str(helper)], stdin=child, stdout=child, stderr=subprocess.DEVNULL)
        try:
            parent.settimeout(6.5)
            yield parent
        finally:
            if process.poll() is None:
                process.terminate()
            try:
                process.wait(timeout=0.3)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


def pinned(ctx, raw, peer, stack):
    sock = stack.enter_context(ctx.wrap_socket(raw, server_hostname="pulse.local"))
    if sock.getpeercert(binary_form=True) != ssl.PEM_cert_to_DER_cert(peer["cert"]):
        raise ssl.SSLCertVerificationError("Certificate mismatch")
    return sock


def request(peer, route, data, *, response_timeout=DISCOVERY_TIMEOUT):
    global _radio_retry, last_transport
    ctx = ssl.create_default_context(cadata=peer["cert"])
    helper = radio_helper() if route == "/mcp" and peer.get("trusted") and not peer.get("_wifi_only") else None
    with contextlib.ExitStack() as stack:
        sock = None
        if helper and time.monotonic() >= _radio_retry:
            try:
                raw = stack.enter_context(radio_pipe(helper))
                sock = pinned(ctx, raw, peer, stack)
            except OSError:
                # No HTTP data sent. The saved Wi-Fi route still needs the exact same pin.
                stack.close()
                _radio_retry = time.monotonic() + 20
        bluetooth = sock is not None
        if not bluetooth:
            try:
                raw = stack.enter_context(socket.create_connection((peer["host"], peer["port"]), timeout=CONNECT_TIMEOUT))
                sock = pinned(ctx, raw, peer, stack)
            except OSError:
                # An unreachable LAN must not suppress the next Bluetooth attempt.
                _radio_retry = 0.0
                raise
        headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
        if bluetooth:
            headers["Host"] = "pulse.local"
        if route == "/mcp":
            headers["Authorization"] = "Bearer " + peer["token"]
            if "clients" in peer:
                headers["X-BodyReadout-Clients"] = str(peer.get("client_version", 0)) + "," + ",".join(peer["clients"])
                if peer.get("_client") in peer["clients"]:
                    headers["X-BodyReadout-Client"] = peer["_client"]
        # Use the authenticated socket only. Never let http.client open an extra connection.
        conn = http.client.HTTPSConnection(peer["host"], peer["port"], context=ctx, timeout=CONNECT_TIMEOUT)
        conn.auto_open = False
        conn.sock = sock
        stack.callback(conn.close)
        try:
            conn.request("POST", route, data, headers)
            sock.settimeout(response_timeout)
            response = conn.getresponse()
            if response.status not in (200, 202):
                raise ValueError("Phone refused request")
            result = response.read()
            last_transport = "Bluetooth" if bluetooth else "Wi-Fi"
            return result
        except (OSError, http.client.HTTPException) as exc:
            # Bridge.exchange alone decides whether a sent request can be replayed.
            if bluetooth:
                _radio_retry = time.monotonic() + 20
            if isinstance(exc, TimeoutError):
                raise ResponseTimeout from exc
            raise


def private_endpoint(endpoint):
    host, port = endpoint.strip().split(":")
    ip = ipaddress.IPv4Address(host)
    if not any(ip in ipaddress.IPv4Network(net) for net in ("10.0.0.0/8","172.16.0.0/12","192.168.0.0/16")):
        raise ValueError("Use the phone's private Wi-Fi address")
    if not 1 <= int(port) <= 65535:
        raise ValueError("Check the port")
    return host, int(port)


def connect(endpoint, fingerprint, code, supports_trust=False):
    host, port = private_endpoint(endpoint)
    if not re.fullmatch(r"[0-9]{10}", code):
        raise ValueError("Check the address and the ten-digit code")
    check = fingerprint.strip().lower().replace(" ", "")
    if not re.fullmatch("[a-f0-9]{24}", check):
        raise ValueError("Check the fingerprint")
    cert = ssl.get_server_certificate((host, int(port)), timeout=6)
    actual = hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert)).hexdigest()
    if not secrets.compare_digest(check, actual[:24]):
        raise ValueError("Certificate mismatch")
    peer = dict(host=host, port=int(port), cert=cert)
    reply = json.loads(request(peer, "/pair", json.dumps(dict(code=code, supportsTrust=supports_trust))))
    peer["token"] = reply["token"]
    if supports_trust and reply.get("trusted") is True:
        peer["trusted"] = True
    return peer


def save_peer(path, peer):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False, mode="w") as f:
        try:
            json.dump(peer, f)
            f.close()
            os.replace(f.name, path)
        finally:
            if os.path.exists(f.name):
                os.unlink(f.name)


def pair(path):
    peer = connect(input("Phone IP and port: "),
                   input("Enter the 24 fingerprint characters shown on the phone: "),
                   getpass.getpass("One-time phone code: "))
    save_peer(path, peer)


class Bridge:
    """Provide stdio notifications without keeping a phone HTTP stream alive."""
    subscribable = {"bodyreadout://workout", "bodyreadout://arrivals", "bodyreadout://meals/pending"}

    def __init__(self, peer):
        self.peer = peer
        self.watching = {}
        self.read_only = set()

    def send(self, message):
        report = message.get("method") in ("tools/call", "resources/read")
        data = request(self.peer, "/mcp", json.dumps(message),
                       response_timeout=REPORT_TIMEOUT if report else DISCOVERY_TIMEOUT)
        return json.loads(data) if data else None

    def exchange(self, message, *, polling=False):
        method = message.get("method")
        safe = method in ("initialize", "ping", "tools/list", "resources/list", "resources/read")
        if method == "tools/call":
            params = message.get("params")
            name = params.get("name") if isinstance(params, dict) else None
            safe = isinstance(name, str) and name in self.read_only
        for attempt in range(2):
            try:
                # Every attempt opens a new TLS connection. DesktopBridge.send also
                # checks the current grant before every attempt, including retries.
                reply = self.send(message)
                if method == "tools/list" and reply and "result" in reply:
                    self.read_only = {t["name"] for t in reply["result"]["tools"]
                                      if t.get("annotations", {}).get("readOnlyHint") is True}
                return reply
            except (ssl.SSLCertVerificationError, ValueError) as exc:
                raise PhoneUnavailable("Phone verification or request failed. Check access in BodyReadout.") from exc
            except (OSError, http.client.HTTPException) as exc:
                if isinstance(exc, ResponseTimeout) and method in ("tools/call", "resources/read"):
                    if not safe:
                        raise PhoneUnavailable("Timed out waiting for the phone. The outcome is unknown. "
                                               "Check the phone before repeating this action.") from exc
                    if polling:
                        raise PhoneUnavailable("Background refresh timed out.") from exc
                    # The phone may still be computing the report. Check the link
                    # once without starting another copy of the same work.
                    ping = self.exchange(dict(jsonrpc="2.0", id="check", method="ping"), polling=True)
                    if not ping or "result" not in ping:
                        raise PhoneUnavailable("Phone check failed. Check access in BodyReadout.") from exc
                    raise PhoneUnavailable(f"Report timed out after {REPORT_TIMEOUT} seconds. "
                                           "The phone is reachable. Try a shorter date range or retry later.") from exc
                if safe and not attempt and not polling:
                    time.sleep(RETRY_DELAY)
                    continue
                detail = ("Check Bluetooth or Wi-Fi and make sure sharing is active in BodyReadout on the phone." if safe else
                          "The outcome is unknown. Check the phone before repeating this action.")
                raise PhoneUnavailable("Phone connection interrupted. " + detail) from exc

    def read(self, uri, *, polling=False):
        response = self.exchange(dict(jsonrpc="2.0", id="poll", method="resources/read", params=dict(uri=uri)),
                                 polling=polling)
        if "result" not in response:
            raise ValueError("Unavailable resource")
        return response["result"]["contents"][0]["text"]

    def handle(self, msg):
        try:
            return self._handle(msg)
        except PhoneUnavailable as exc:
            if "id" not in msg:
                return None
            answer = dict(jsonrpc="2.0", id=msg["id"])
            if msg.get("method") == "tools/call":
                return answer | dict(result=dict(isError=True, content=[dict(type="text", text=str(exc))]))
            return answer | dict(error=dict(code=-32001, message=str(exc)))

    def _handle(self, msg):
        method = msg.get("method")
        if method in ("resources/subscribe", "resources/unsubscribe"):
            if "id" not in msg:
                return None
            answer = dict(jsonrpc="2.0", id=msg["id"])
            try:
                uri = msg["params"]["uri"]
                if uri not in self.subscribable or msg.get("jsonrpc") != "2.0":
                    raise ValueError
                if method == "resources/subscribe":
                    self.watching[uri] = self.read(uri)
                else:
                    self.watching.pop(uri, None)
                return answer | dict(result={})
            except (KeyError, TypeError, ValueError):
                return answer | dict(error=dict(code=-32602, message="Subscription unavailable"))
        response = self.exchange(msg)
        if method == "initialize" and response and "result" in response:
            response["result"]["capabilities"]["resources"]["subscribe"] = True
        return response

    def updates(self):
        for uri in self.watching:
            try:
                value = self.read(uri, polling=True)
            except (PhoneUnavailable, ValueError):
                # Preserve the subscription and let foreground calls proceed.
                return
            if value != self.watching[uri]:
                self.watching[uri] = value
                yield dict(jsonrpc="2.0", method="notifications/resources/updated", params=dict(uri=uri))

    def run(self):
        incoming = queue.Queue(maxsize=32)

        def reader():
            try:
                for line in iter(lambda: os.read(sys.stdin.fileno(), 65536), b""):
                    incoming.put(line)
            finally:
                incoming.put(None)

        threading.Thread(target=reader, daemon=True).start()
        partial = b""
        deadline = time.monotonic() + 3
        while True:
            if time.monotonic() >= deadline:
                for update in self.updates():
                    print(json.dumps(update), flush=True)
                deadline = time.monotonic() + 3
            try:
                chunk = incoming.get(timeout=max(0, deadline-time.monotonic()) if self.watching else None)
            except queue.Empty:
                continue
            if chunk is None:
                return
            *lines, partial = (partial + chunk).split(b"\n")
            if len(partial) > 32768:
                raise ValueError("Oversized request")
            for line in lines:
                response = self.handle(json.loads(line))
                if response:
                    print(json.dumps(response), flush=True)


def main():
    from pulse_insights.platform_io import data_path, private_dir
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pair", action="store_true")
    parser.add_argument("--forget", action="store_true")
    args = parser.parse_args()
    path = private_dir(data_path("tracker")) / "phone-mcp.json"
    if args.forget:
        path.unlink(missing_ok=True)
    elif args.pair:
        pair(path)
    else:
        peer = json.loads(path.read_text())
        Bridge(peer).run()


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, http.client.HTTPException):
        sys.exit("Phone connection unavailable. Check the session and repeat --pair.")
