"""Web pages for a TV, tablet or phone on the home network.

The only things they can change are the strength log, the chosen route and, with a password, sleep data. Anyone on the same network
can open them, so don't expose the port to the internet.
"""
import hashlib
import ipaddress
import json
import logging
import re
import threading
import time
from contextlib import closing
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from importlib import resources

from . import health, live, routes, strength

log = logging.getLogger(__name__)


def _local_name(host):
    """Reject requests aimed at a public domain name (DNS rebinding)."""
    name = host.rsplit(":", 1)[0].strip("[]").lower()
    try:
        return ipaddress.ip_address(name).is_private
    except ValueError:
        return name == "localhost" or name.endswith(".local")


def make_server(db_path, config, port):
    static = resources.files(__package__) / "static"
    page, figures = (static / "tv.html").read_bytes(), (static / "figure.js").read_bytes()
    files = {"/": ("text/html; charset=utf-8", page), "/figure.js": ("text/javascript; charset=utf-8", figures),
             **{f"/{n}": ("text/html; charset=utf-8", (static / f"{n}.html").read_bytes())
                for n in ("history", "strength", "routes")},
             **{f"/{n}": ("text/javascript; charset=utf-8", (static / n).read_bytes())
                for n in ("rider.js", "route.js", "maplibre-gl.js")},
             "/still.mp4": ("video/mp4", (static / "still.mp4").read_bytes()),
             "/maplibre-gl.css": ("text/css; charset=utf-8", (static / "maplibre-gl.css").read_bytes())}
    actions = {f"/strength/{k}": f for k, f in {"start": lambda db, b: strength.start(db), "undo": lambda db, b: strength.undo(db),
               "finish": lambda db, b: strength.finish(db),
               "set": lambda db, b: strength.log_set(db, int(b["n"]), int(b["amount"]), b["effort"])}.items()}
    actions["/routes/choose"] = lambda db, b: routes.choose(db, b["kind"], b["route"], live.live_distance(db, b["kind"]))
    version = hashlib.sha256(page + figures + files["/rider.js"][1] + files["/route.js"][1]).hexdigest()[:12]

    strength.spare(config.avoid)
    seen, maps = {}, {}

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if not _local_name(self.headers.get("Host", "")):
                return self._send(403, "text/plain", b"Open this page by its local address.")
            if file := files.get(self.path.split("?")[0]):
                return self._send(200, *file)
            if m := re.fullmatch(r"/state(?:\?map=([a-z-]{1,20}))?", self.path):
                if m[1] and m[1] not in ("none", maps.get(self.client_address[0])):
                    maps[self.client_address[0]] = m[1]
                    log.info("3D map on %s: %s", self.client_address[0], m[1])
                seen[self.client_address[0]] = time.time()
                return self._json(lambda db: {**live.state(db, weight_kg=config.weight_kg),
                                              "units": config.units, "page": version})
            if self.path == "/strength/state":
                return self._json(strength.state)
            if self.path == "/routes/list":
                return self._json(lambda db: {"units": config.units,
                                              "routes": routes.listing(db, lambda k: live.live_distance(db, k))})
            if (m := re.fullmatch(r"/routes/([a-z-]+)", self.path)) and m[1] in routes.load():
                return self._send(200, "application/json", json.dumps(routes.load()[m[1]]).encode())
            if self.path == "/workouts":
                return self._json(lambda db: {"workouts": live.history(db), "units": config.units})
            if m := re.fullmatch(r"/workouts/(\d{1,9})", self.path):
                return self._json(lambda db: live.detail(db, int(m[1])))
            self._send(404, "text/plain", b"Not found")

        def do_POST(self):
            if self.path == "/health":
                return self._health()
            # Browsers won't let another website add this header, so only our own page can log sets.
            if not _local_name(self.headers.get("Host", "")) or self.headers.get("X-Workout") != "1":
                return self._send(403, "text/plain", b"Not allowed")
            action = actions.get(self.path)
            if action is None:
                return self._send(404, "text/plain", b"Not found")
            try:
                size = int(self.headers.get("Content-Length", 0))
                if not 0 < size <= 1000:
                    raise ValueError("size")
                body = json.loads(self.rfile.read(size))
                with closing(strength.open_db(db_path)) as db:
                    action(db, body)
            except (ValueError, KeyError, TypeError):
                return self._send(400, "text/plain", b"Not understood")
            self._json(strength.state if self.path.startswith("/strength/") else lambda db: {"ok": True})

        def _health(self):
            size = int(self.headers.get("Content-Length") or 0)
            if not _local_name(self.headers.get("Host", "")) or not health.allowed(self.headers.get("X-Workout-Token")):
                return self._send(403, "text/plain", b"Not allowed")
            if not 0 < size <= health.LIMIT:
                return self._send(413, "text/plain", b"Too large")
            try:
                with closing(strength.open_db(db_path)) as db:
                    nights, readings = health.save(db, json.loads(self.rfile.read(size)))
            except (ValueError, KeyError, TypeError, AttributeError) as e:
                log.warning("sleep data not understood: %r", e)
                return self._send(400, "text/plain", b"Not understood")
            log.info("sleep data: %d nights, %d readings", nights, readings)
            self._send(200, "application/json", b'{"ok": true}')

        def _json(self, query):
            with closing(live.connect(db_path)) as db:
                body = query(db)
            if body is None:
                return self._send(404, "text/plain", b"Not found")
            self._send(200, "application/json", json.dumps(body).encode())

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
