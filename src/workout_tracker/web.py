"""Read-only web page for a TV, tablet or phone on the home network.

It only answers GET requests and can't change anything. Anyone on the same
network can open it, so don't expose the port to the internet.
"""
import hashlib
import ipaddress
import json
import logging
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from importlib import resources

from . import live

log = logging.getLogger(__name__)


def _local_name(host):
    """Reject requests aimed at a public domain name (DNS rebinding)."""
    name = host.rsplit(":", 1)[0].strip("[]").lower()
    try:
        return ipaddress.ip_address(name).is_private
    except ValueError:
        return name == "localhost" or name.endswith(".local")


def make_server(db_path, config, port):
    page = resources.files(__package__).joinpath("static/tv.html").read_bytes()
    version = hashlib.sha256(page).hexdigest()[:12]

    seen = {}

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if not _local_name(self.headers.get("Host", "")):
                return self._send(403, "text/plain", b"Open this page by its local address.")
            if self.path.split("?")[0] == "/":
                return self._send(200, "text/html; charset=utf-8", page)
            if self.path == "/state":
                seen[self.client_address[0]] = time.time()
                db = live.connect(db_path)
                try:
                    body = {**live.state(db, weight_kg=config.weight_kg), "units": config.units, "page": version}
                finally:
                    db.close()
                return self._send(200, "application/json", json.dumps(body).encode())
            self._send(404, "text/plain", b"Not found")

        def _send(self, code, kind, body):
            self.send_response(code)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *_):
            pass

    server = ThreadingHTTPServer(("0.0.0.0", port), Handler)
    server.seen = seen  # who has the page open: address -> last request
    return server


def start(db_path, config):
    """Serve in the background. Tracking carries on if the port is taken."""
    try:
        server = make_server(db_path, config, config.web_port)
    except OSError as e:
        log.error("TV page not available: %s", e)
        return None
    server.daemon_threads = True
    threading.Thread(target=server.serve_forever, daemon=True).start()
    log.info("TV page on port %s", config.web_port)
    return server
