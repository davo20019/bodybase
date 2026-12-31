"""Mac assistant setup. Only the app's private stdin pipe carries pairing details."""
import base64
import http.client
import io
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import threading
import time
import tomllib
import zipfile

import phone_mcp
from pulse_insights.platform_io import data_path, private_dir, lock_directory

NAME = "bodyreadout-phone"
CLIENTS = ("codex", "claude", "desktop", "chatgpt", "aidaemon", "custom")
TOML = {"codex": "mcp_servers", "aidaemon": "mcp"}


class SetupError(Exception):
    """Message safe to show without leaking inputs, paths or server responses."""


def settings(client):
    home = Path.home()
    if client == "codex":
        return Path(os.getenv("CODEX_HOME", home / ".codex")) / "config.toml"
    if client == "claude":
        folder = os.getenv("CLAUDE_CONFIG_DIR")
        return (Path(folder) if folder else home) / ".claude.json"
    if client == "desktop":
        return home / "Library/Application Support/Claude/claude_desktop_config.json"
    if client == "aidaemon":
        return home / ".aidaemon/config.toml"
    raise SetupError("Choose an assistant.")


def entry(client, executable):
    server = dict(command=executable, args=["--phone-mcp", client])
    if client == "codex":
        server["default_tools_approval_mode"] = "prompt"
    if client == "claude":
        server["type"] = "stdio"
    return server


def plugin(executable):
    """Local ChatGPT Desktop compatibility package. No phone or account credentials."""
    # Desktop can install a portable manifest without registering its MCP server.
    # Name this separately from the user's standalone Codex bridge.
    manifest = {
        "name": NAME, "version": "1.0.1", "mcpServers": "./.mcp.json",
        "description": "Use reports temporarily shared by your phone through BodyReadout on this Mac.",
        "interface": {"displayName": "BodyReadout",
                      "shortDescription": "Use reports shared by your paired phone on this Mac."},
    }
    server = entry("chatgpt", executable) | {"type": "stdio"}
    mcp = {"mcpServers": {"bodyreadout-desktop": server}}
    stream = io.BytesIO()
    with zipfile.ZipFile(stream, "w") as archive:
        archive.writestr(zipfile.ZipInfo(".codex-plugin/plugin.json"), json.dumps(manifest))
        archive.writestr(zipfile.ZipInfo(".mcp.json"), json.dumps(mcp))
    return base64.b64encode(stream.getvalue()).decode("ascii")


def snippet(client, executable):
    if client == "chatgpt":
        return plugin(executable)
    server = entry(client, executable)
    if client in TOML:
        return f"[{TOML[client]}.{NAME}]\n" + "".join(
            f"{k} = {json.dumps(v, ensure_ascii=False)}\n" for k, v in server.items())
    return json.dumps({"mcpServers": {NAME: server}}, indent=2, ensure_ascii=False)


def unique_keys(pairs):
    values = dict(pairs)
    if len(values) != len(pairs):
        raise ValueError("Duplicate keys")
    return values


def parse(client, raw):
    if client in TOML:
        return tomllib.loads(raw)
    return json.loads(raw, object_pairs_hook=unique_keys) if raw else {}


MARKET = "bodyreadout-local"
DESKTOP_ID = NAME + "@" + MARKET
PUBLIC_PLUGIN = "bodyreadout@davo20019"


def desktop_cli():
    for folder in (Path("/Applications"), Path.home()/"Applications"):
        tool = folder / "ChatGPT.app/Contents/Resources/codex-cli/CodexCLI.app/Contents/MacOS/codex"
        if tool.is_file() and os.access(tool, os.X_OK):
            return tool
    return None


def desktop_config(executable, action):
    """Install only on explicit Connect. Keep the desktop plugin on this Mac."""
    base = data_path("tracker") / "Desktop Plugins"
    path = settings("codex")
    preferences = tomllib.loads(path.read_bytes().decode()) if path.exists() else {}
    plugins = preferences.get("plugins", {})
    registered = preferences.get("marketplaces", {}).get(MARKET)
    if plugins.get(PUBLIC_PLUGIN, {}).get("enabled") is True:
        return "marketplace"
    cli = desktop_cli()
    if cli is None:
        return "manual"
    # The CLI canonicalizes macOS aliases such as /var -> /private/var.
    if registered is not None and (registered.get("source_type") != "local" or
                                   registered.get("source") not in (str(base), str(base.resolve()))):
        raise SetupError("Another marketplace uses the BodyReadout name. Check ChatGPT plugin settings.")
    catalog = dict(name=MARKET, interface={"displayName": "BodyReadout"}, plugins=[
        dict(name=NAME, source=dict(source="local", path="./plugins/"+NAME),
             policy=dict(installation="AVAILABLE", authentication="ON_INSTALL"), category="Productivity")
    ])
    files = {base/".agents/plugins/marketplace.json": catalog}
    with zipfile.ZipFile(io.BytesIO(base64.b64decode(plugin(executable)))) as archive:
        for name in (".codex-plugin/plugin.json", ".mcp.json"):
            files[base/"plugins"/NAME/name] = json.loads(archive.read(name))
    complete = True
    for file, expected in files.items():
        if any(p.is_symlink() for p in (file, *file.parents) if p == base or base in p.parents):
            raise SetupError("The desktop plugin folder contains a link. Check the installation.")
        if not file.exists():
            complete = False
        elif json.loads(file.read_bytes()) != expected:
            raise SetupError("Another plugin configuration exists. Check the installation before replacing it.")
    ready = complete and registered and plugins.get(DESKTOP_ID, {}).get("enabled")
    if action is None or (action == "connect" and ready):
        return "ready" if ready else "available"

    def run(*args):
        try:
            result = subprocess.run([cli, "plugin", *args, "--json"], timeout=15, check=True,
                                    stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, cwd=base)
            return json.loads(result.stdout)
        except (OSError, subprocess.SubprocessError, ValueError):
            raise SetupError("ChatGPT couldn’t update the local plugin. Check its settings and retry.") from None

    if action == "remove" and ready:
        run("remove", DESKTOP_ID)
        return "available"
    if action != "connect":
        raise SetupError("Refresh the assistant list first.")
    if not path.is_absolute() or path.is_symlink():
        raise SetupError("Linked or relative settings must be edited manually.")
    # The bundled CLI expects its profile directory to exist for a custom CODEX_HOME.
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    for file, contents in files.items():
        file.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        if not file.exists():
            with file.open("x", encoding="utf-8") as stream:
                json.dump(contents, stream, indent=2)
    if not registered:
        run("marketplace", "add", str(base))
    run("add", DESKTOP_ID)
    entries = run("list", "--marketplace", MARKET)["installed"]
    if not any(p["pluginId"] == DESKTOP_ID and p["enabled"] for p in entries):
        raise SetupError("Enable BodyReadout in ChatGPT Desktop and try again.")
    return "ready"


def config(client, executable, action=None):
    """Preserve other servers, even if an app already has a similarly named entry."""
    if client == "chatgpt":
        return desktop_config(executable, action)
    if client == "custom":
        return "manual"
    if client == "claude":
        folder = Path(os.getenv("CLAUDE_CONFIG_DIR") or Path.home() / ".claude")
        prefs = folder / "settings.json"
        if prefs.is_file() and parse(client, prefs.read_text()).get("enabledPlugins", {}).get(PUBLIC_PLUGIN) is True:
            return "marketplace"
    path = settings(client)
    if path.is_symlink() or not path.is_absolute():
        raise SetupError("Linked or relative settings must be edited manually.")
    if not path.exists() and client == "aidaemon":
        return "manual"
    old = path.read_bytes() if path.exists() else None
    raw = (old or b"").decode()
    group = TOML.get(client, "mcpServers")
    data = parse(client, raw)
    servers = data.setdefault(group, {})
    current = servers.get(NAME)
    expected = entry(client, executable)
    legacy = (client == "codex" and isinstance(current, dict)
              and isinstance(current.get("args"), list) and len(current["args"]) == 2
              and current["args"][0] == "-B" and str(current["args"][1]).endswith("/tools/phone_mcp.py")
              and set(current) == set(expected) and current["default_tools_approval_mode"] == "prompt")
    state = ("ready" if current == expected else "legacy" if legacy else
             "conflict" if NAME in servers else "available")
    if not action or (action == "connect" and state == "ready"):
        return state
    if (action, state) not in {("connect", "available"), ("replace", "legacy"), ("remove", "ready")}:
        raise SetupError("Settings changed. Refresh before trying again.")
    if action == "remove":
        del servers[NAME]
    else:
        servers[NAME] = expected
    if client in TOML:
        if current is not None:
            # Only rewrite a plain table. Verify the complete parsed document below.
            header = re.escape(f"[{group}.{NAME}]")
            match = re.search(rf"(?m)^{header}[ \t]*\r?\n", raw)
            if not match:
                raise SetupError("Remove this custom entry in the assistant’s settings first.")
            tail = raw[match.end():]
            lines = tail.splitlines(keepends=True)
            for i, line in enumerate(lines):
                if line.lstrip().startswith("["):
                    break
                if re.match(r"^\s*(command|args|default_tools_approval_mode)\s*=", line):
                    lines[i] = ""
            raw = raw[:match.start()] + "".join(lines)
        if action != "remove":
            raw += "\n" + snippet(client, executable)
        if not servers and group not in parse(client, raw):
            del data[group]
    else:
        raw = json.dumps(data, indent=2, ensure_ascii=False, allow_nan=False) + "\n"
    if parse(client, raw) != data:
        raise SetupError("Couldn’t safely update these settings. No changes made.")
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
        try:
            f.write(raw.encode())
            f.close()
            if path.is_symlink() or (path.read_bytes() if path.exists() else None) != old:
                raise SetupError("The assistant changed its settings. Close it and try again.")
            os.replace(f.name, path)
        finally:
            Path(f.name).unlink(missing_ok=True)
    return "ready" if action != "remove" else "available"


def session_path():
    return private_dir(data_path("tracker")) / "desktop-phone-mcp.json"


def session(path):
    if path.is_symlink():
        raise SetupError("Remove the linked phone pairing file first.")
    if not path.exists():
        return None
    peer = json.loads(path.read_text())
    if peer.get("trusted") is not True and peer["until"] <= time.time():
        return None
    return peer


class DesktopBridge(phone_mcp.Bridge):
    def __init__(self, client):
        self.client = client
        self.path = session_path()
        super().__init__(self.grant())
        self.last_send = time.monotonic()

    def grant(self):
        peer = session(self.path)
        if not peer or self.client not in CLIENTS or self.client not in peer["clients"]:
            raise SetupError("Pair your phone and connect this assistant in BodyReadout.")
        return peer

    def current_peer(self):
        # A disconnected process must never follow a later, possibly broader grant.
        current = self.grant()
        if (current["token"] != self.peer["token"] or
                current.get("grants", {}).get(self.client) != self.peer.get("grants", {}).get(self.client)):
            raise SetupError("Phone session changed. Reconnect the assistant.")
        return dict(current, _client=self.client)

    def send(self, message):
        self.peer = self.current_peer()
        self.last_send = time.monotonic()
        return super().send(message)

    def run(self):
        # The stdio connection may be idle for hours. A separate, low-frequency
        # ping lets the phone expire closed clients without delaying tool calls.
        stopped = threading.Event()
        def check_in():
            while not stopped.wait(45):
                if time.monotonic() - self.last_send < 40:
                    continue
                try:
                    presence(self.current_peer())
                except SetupError:
                    return
                except (ValueError, KeyError, OSError):
                    continue
        threading.Thread(target=check_in, daemon=True).start()
        try:
            super().run()
        finally:
            stopped.set()


def presence(peer):
    """Best effort only. Local disconnect and forget must also work offline."""
    try:
        phone_mcp.Bridge(peer).send(dict(jsonrpc="2.0", id=1, method="ping", params={}))
    except (ValueError, OSError, http.client.HTTPException):
        pass


def clients_changed(path, peer):
    peer["client_version"] = peer.get("client_version", 0) + 1
    phone_mcp.save_peer(path, peer)
    presence(peer)


def inspect_phone(peer):
    bridge = phone_mcp.Bridge(peer)
    def rpc(method):
        return bridge.send(dict(jsonrpc="2.0", id=1, method=method, params={}))["result"]
    if rpc("initialize")["serverInfo"]["name"] != NAME:
        raise SetupError("Unexpected phone server.")
    listing = rpc("tools/list")
    tools = listing["tools"]
    meta = listing.get("_meta", {})
    actions = meta.get("bodyreadout/actions", [])
    revision = meta.get("bodyreadout/revision", "")
    writes = {t["name"] for t in tools if t["annotations"]["readOnlyHint"] is not True}
    if peer.get("trusted"):
        # Older phones offer read-only trust. Require explicit phone approval
        # for each optional group, including access to otherwise read-only photos.
        permitted = set()
        if "coach" in actions:
            permitted.add("show_on_workout_screen")
        if "meal_agent" in actions:
            permitted.update(("claim_meal", "save_meal_analysis", "release_meal"))
        protected = {"get_meal_photo", "list_pending_meals"} & {t["name"] for t in tools}
        if (writes != permitted or (actions and not revision)
                or set(actions) - {"coach", "meal_agent"}
                or (protected and "meal_agent" not in actions)):
            raise SetupError("Check approved permissions in Sharing on the phone.")
    return dict(tools=len(tools), writes=len(writes), revision=revision, actions=actions,
                resources=len(rpc("resources/list")["resources"]))


def setup(request, executable):
    action = request["action"]
    client = request.get("client")
    path = session_path()
    details = None
    if action == "pair":
        if (session(path) or {}).get("trusted"):
            raise SetupError("Forget the trusted phone before pairing another one.")
        try:
            peer = phone_mcp.connect(request["address"], request["fingerprint"], request["code"], True)
        except ValueError as e:
            if str(e) == "Certificate mismatch":
                raise SetupError("Fingerprint mismatch. Check the code on your phone. No PIN was sent.") from None
            raise SetupError("Check the address, fingerprint and code. Start a new session if the code expired.") from None
        peer.update(clients=[], grants={})
        if not peer.get("trusted"):
            peer["until"] = time.time()+900
        phone_mcp.save_peer(path, peer)
    elif action == "address":
        peer = session(path)
        if not peer or not peer.get("trusted"):
            raise SetupError("Pair a trusted phone first.")
        peer["host"], peer["port"] = phone_mcp.private_endpoint(request["address"])
        details = inspect_phone(dict(peer, _wifi_only=True))
        phone_mcp.save_peer(path, peer)
    elif action == "forget":
        current = session(path)
        path.unlink(missing_ok=True)
        if current:
            presence(dict(current, clients=[], client_version=current.get("client_version", 0)+1))
    elif action not in ("status", "check"):
        if client not in CLIENTS or action not in ("connect", "replace", "disconnect", "remove"):
            raise SetupError("Unknown assistant action.")
        peer = session(path)
        if action in ("disconnect", "remove"):
            if peer and client in peer["clients"]:
                peer["clients"].remove(client)
                peer.get("grants", {}).pop(client, None)
                clients_changed(path, peer)
            if action == "remove":
                config(client, executable, "remove")
        else:
            if not peer:
                raise SetupError("Start sharing on the phone and pair it first.")
            details = inspect_phone(peer)
            config(client, executable, action)
            if client not in peer["clients"]:
                peer["clients"].append(client)
                peer.setdefault("grants", {})[client] = secrets.token_hex(16)
                clients_changed(path, peer)
    peer = session(path)
    if peer is None:
        path.unlink(missing_ok=True)
    result = dict(status="unpaired", clients=[])
    if peer:
        result["trusted"] = peer.get("trusted", False)
        try:
            if action == "status" and peer.get("details"):
                ping = phone_mcp.Bridge(peer).send(dict(jsonrpc="2.0", id=1, method="ping",
                    params={"_meta":{"bodyreadout/permissions":True}}))
                revision = ping["result"].get("_meta", {}).get("bodyreadout/revision", "")
                if revision == peer["details"].get("revision", ""):
                    details = peer["details"]
            if details is None:
                details = inspect_phone(peer)
            if peer.get("details") != details:
                peer["details"] = details
                phone_mcp.save_peer(path, peer)
            result.update(details, status="paired", clients=peer["clients"], transport=phone_mcp.last_transport)
        except (ValueError, KeyError, OSError, http.client.HTTPException):
            result.update(status="offline", clients=peer["clients"])
    rows = []
    for name in CLIENTS:
        try:
            state = config(name, executable)
        except (ValueError, AttributeError, TypeError, OSError, SetupError):
            state = "conflict"
        rows.append(dict(id=name, state=state, snippet=snippet(name, executable)))
    return dict(result, rows=rows)


def main(executable):
    try:
        if sys.argv[1] == "--phone-mcp":
            DesktopBridge(sys.argv[2]).run()
            return
        request = json.loads(sys.stdin.buffer.readline(4096))
        with lock_directory(session_path().parent):
            result = setup(request, executable)
    except Exception as error:
        message = str(error) if isinstance(error, SetupError) else "Check sharing, private Wi-Fi and assistant settings, then try again."
        if sys.argv[1] == "--phone-mcp":
            print(message, file=sys.stderr)
            return
        result = dict(error=message)
    print(json.dumps(result), flush=True)
