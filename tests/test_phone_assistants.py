"""Only simulated clients, isolated preferences and ephemeral phone credentials."""
import json
from pathlib import Path
import sys
import base64
import io
import zipfile
import tomllib

import pytest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
import phone_assistants as setup
import phone_mcp as mcp

APP = "/Applications/BodyReadout.app/Contents/MacOS/BodyReadout"


@pytest.fixture(autouse=True)
def private_home(tmp_path, monkeypatch):
    monkeypatch.setattr(Path, "home", lambda: tmp_path)
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path/"tracker"))
    for key in ("CODEX_HOME", "CLAUDE_CONFIG_DIR"):
        monkeypatch.delenv(key, raising=False)


@pytest.mark.parametrize("client", ["codex", "claude", "desktop", "aidaemon"])
def test_setup_preserves_other_settings(client):
    path = setup.settings(client)
    path.parent.mkdir(parents=True, exist_ok=True)
    group = setup.TOML.get(client, "mcpServers")
    other = {group: {"other": {"command": "different"}}, "title": "é"}
    raw = (f'# keep this\ntitle = "é"\n[{group}.other]\ncommand = "different"\n'
           if client in setup.TOML else json.dumps(other))
    path.write_text(raw, encoding="utf-8")
    original = path.read_bytes()
    assert setup.config(client, APP) == "available"
    assert setup.config(client, APP, "connect") == "ready"
    assert setup.config(client, APP, "connect") == "ready"
    changed = setup.parse(client, path.read_text(encoding="utf-8"))
    assert changed[group].pop(setup.NAME) == setup.entry(client, APP)
    assert changed == other
    if client in setup.TOML:
        assert path.read_bytes().startswith(original)
    assert setup.config(client, APP, "remove") == "available"
    assert setup.parse(client, path.read_text(encoding="utf-8")) == other


def test_codex_migration_requires_confirmation():
    p = setup.settings("codex")
    p.parent.mkdir()
    raw = b'''[mcp_servers.bodyreadout-phone]
command = "/old/python"
args = ["-B", "/old/tools/phone_mcp.py"]
default_tools_approval_mode = "prompt"
[projects.example]
trust_level = "untrusted"
'''
    p.write_bytes(raw)
    assert setup.config("codex",APP) == "legacy"
    with pytest.raises(setup.SetupError):
        setup.config("codex", APP, "connect")
    assert p.read_bytes() == raw
    setup.config("codex", APP, "replace")
    doc = tomllib.loads(p.read_text())
    assert doc["projects"]["example"]["trust_level"] == "untrusted"
    assert doc["mcp_servers"][setup.NAME]["default_tools_approval_mode"] == "prompt"


@pytest.mark.parametrize("client", ["claude","codex"])
def test_conflicting_entries_are_never_replaced(client):
    path = setup.settings(client)
    path.parent.mkdir(exist_ok=True)
    path.write_text(setup.snippet(client, "other"))
    for action in ("connect", "replace", "remove"):
        with pytest.raises(setup.SetupError):
            setup.config(client, APP, action)
    assert path.read_text() == setup.snippet(client, "other")


def test_private_endpoints_and_pin_checked_before_sending_code(monkeypatch):
    def unexpected(*args):
        pytest.fail("Sent a code without a verified fingerprint")
    monkeypatch.setattr(mcp, "request", unexpected)
    for address in ("192.0.2.1", "127.0.0.1", "0.0.0.0", "example.org", "169.254.0.1"):
        with pytest.raises(ValueError):
            mcp.connect(address+":4321", "a"*24, "0"*10)
    monkeypatch.setattr(mcp.ssl, "get_server_certificate", lambda *args, **kwargs: "local")
    monkeypatch.setattr(mcp.ssl, "PEM_cert_to_DER_cert", lambda cert: b"local")
    with pytest.raises(ValueError,match="Certificate mismatch"):
        mcp.connect("10.0.0.9:443", "0"*24, "0"*10)


def test_session_gates_every_request_and_never_exports_pairing(monkeypatch):
    token = "first-generated-token"
    monkeypatch.setattr(mcp, "connect", lambda *args: dict(token=token))
    monkeypatch.setattr(setup, "inspect_phone", lambda peer: dict(tools=17,writes=0,resources=5))
    monkeypatch.setattr(mcp.Bridge, "send", lambda self, msg: "ok")
    def command(action, client="codex"):
        result = setup.setup(dict(action=action,client=client,address="",fingerprint="",code=""), APP)
        assert token not in json.dumps(result)
        return result
    assert command("pair")["clients"] == []
    if sys.platform != "win32":
        assert setup.session_path().stat().st_mode & 0o077 == 0
    with pytest.raises(setup.SetupError):
        setup.DesktopBridge("codex")
    assert command("connect")["clients"] == ["codex"]
    assert token not in setup.settings("codex").read_text()
    active = setup.DesktopBridge("codex")
    assert active.send({}) == "ok"
    with pytest.raises(setup.SetupError):
        setup.DesktopBridge("claude")
    command("disconnect")
    with pytest.raises(setup.SetupError):
        active.send({})
    token = "second-generated-token"
    command("pair")
    command("connect")
    with pytest.raises(setup.SetupError):
        active.send({})
    current = setup.DesktopBridge("codex")
    command("forget")
    with pytest.raises(setup.SetupError):
        current.send({})
    assert not setup.session_path().exists()
    command("pair")
    monkeypatch.setattr(setup.time, "time", lambda: float("inf"))
    assert command("status")["status"] == "unpaired"
    assert not setup.session_path().exists()

def test_desktop_plugin_has_only_the_bridge_command():
    with zipfile.ZipFile(io.BytesIO(base64.b64decode(setup.snippet("chatgpt", APP)))) as archive:
        assert sorted(archive.namelist()) == [".codex-plugin/plugin.json", ".mcp.json"]
        manifest = json.loads(archive.read(".codex-plugin/plugin.json"))
        assert manifest["name"] == setup.NAME
        assert manifest["mcpServers"] == "./.mcp.json"
        assert json.loads(archive.read(manifest["mcpServers"].removeprefix("./")))["mcpServers"] == {
            "bodyreadout-desktop": {"type":"stdio", "command":APP, "args":["--phone-mcp","chatgpt"]}
        }


@pytest.mark.parametrize("client", ["chatgpt", "claude"])
def test_public_marketplace_does_not_add_a_second_server(client, tmp_path, monkeypatch):
    monkeypatch.setattr(setup, "desktop_cli", lambda: None)
    if client == "chatgpt":
        prefs = setup.settings("codex")
        raw = f'[plugins."{setup.PUBLIC_PLUGIN}"]\nenabled = true\n'
    else:
        prefs = tmp_path / ".claude/settings.json"
        raw = json.dumps({"enabledPlugins": {setup.PUBLIC_PLUGIN: True}})
    prefs.parent.mkdir()
    prefs.write_text(raw)
    assert setup.config(client, APP) == "marketplace"
    assert setup.config(client, APP, "connect") == "marketplace"
    assert prefs.read_text() == raw
    assert not setup.settings("claude").exists()
    assert not (tmp_path / "tracker/Desktop Plugins").exists()


def test_chatgpt_installs_only_on_connect_and_removes_only_its_plugin(tmp_path, monkeypatch):
    cli = tmp_path / "codex"
    monkeypatch.setattr(setup, "desktop_cli", lambda: cli)
    monkeypatch.setenv("CODEX_HOME", str(tmp_path / "custom profile"))
    path = setup.settings("codex")
    calls = []

    def run(command, **kwargs):
        assert path.parent.is_dir()
        assert command[:2] == [cli, "plugin"] and command[-1] == "--json"
        assert kwargs["stdin"] == setup.subprocess.DEVNULL
        calls.append(command[2:-1])
        base = kwargs["cwd"]
        if command[2] == "add":
            path.write_text(f'[marketplaces.{setup.MARKET}]\nsource_type = "local"\n'
                            f'source = {json.dumps(str(base))}\n'
                            f'[plugins."{setup.DESKTOP_ID}"]\nenabled = true\n')
            mcp = json.loads((base / "plugins" / setup.NAME / ".mcp.json").read_text())
            assert mcp["mcpServers"]["bodyreadout-desktop"]["args"] == ["--phone-mcp", "chatgpt"]
        result = dict(installed=[dict(pluginId=setup.DESKTOP_ID, enabled=True)])
        return setup.subprocess.CompletedProcess(command, 0, json.dumps(result).encode())

    monkeypatch.setattr(setup.subprocess, "run", run)
    assert setup.config("chatgpt", APP) == "available"
    assert not calls and not path.parent.exists()
    assert setup.config("chatgpt", APP, "connect") == "ready"
    assert setup.config("chatgpt", APP, "connect") == "ready"
    assert setup.config("chatgpt", APP, "remove") == "available"
    assert calls == [["marketplace", "add", str(tmp_path / "tracker/Desktop Plugins")],
                     ["add", setup.DESKTOP_ID], ["list", "--marketplace", setup.MARKET],
                     ["remove", setup.DESKTOP_ID]]


def test_desktop_accepts_canonical_profile_path_but_rejects_other_marketplaces(tmp_path, monkeypatch):
    monkeypatch.setattr(setup, "desktop_cli", lambda: tmp_path / "codex")
    profile = tmp_path / "real"
    profile.mkdir()
    alias = tmp_path / "alias"
    alias.symlink_to(profile, target_is_directory=True)
    monkeypatch.setenv("BODYREADOUT_HOME", str(alias))
    path = setup.settings("codex")
    path.parent.mkdir()
    def register(source):
        path.write_text(f'[marketplaces.{setup.MARKET}]\nsource_type = "local"\n'
                        f'source = {json.dumps(str(source))}\n')
    register(profile / "Desktop Plugins")
    assert setup.config("chatgpt", APP) == "available"
    register(tmp_path / "other")
    with pytest.raises(setup.SetupError, match="Another marketplace"):
        setup.config("chatgpt", APP, "connect")
    assert not (profile / "Desktop Plugins").exists()


def test_connect_timeout_retries_once_with_separate_report_timeout(monkeypatch):
    client = mcp.Bridge({})
    attempts = []
    monkeypatch.setattr(mcp, "RETRY_DELAY", 0)

    def request(peer, route, raw, *, response_timeout):
        msg = json.loads(raw)
        attempts.append((msg["method"], response_timeout))
        if msg["method"] == "tools/list":
            result = {"tools": [{"name": "compare_nights", "annotations": {"readOnlyHint": True}}]}
        elif len(attempts) == 2:
            raise TimeoutError("simulated connect timeout")
        else:
            result = {"content": [{"type": "text", "text": "generated"}]}
        return json.dumps(dict(jsonrpc="2.0", id=msg["id"], result=result)).encode()

    monkeypatch.setattr(mcp, "request", request)
    client.handle(dict(jsonrpc="2.0", id=1, method="tools/list"))
    reply = client.handle(dict(jsonrpc="2.0", id=2, method="tools/call", params={"name": "compare_nights"}))
    assert reply["id"] == 2 and reply["result"]["content"][0]["text"] == "generated"
    assert attempts == [("tools/list", mcp.DISCOVERY_TIMEOUT), ("tools/call", mcp.REPORT_TIMEOUT),
                        ("tools/call", mcp.REPORT_TIMEOUT)]
    assert mcp.REPORT_TIMEOUT >= 45


@pytest.mark.parametrize("failure,expected", [
    (None, "The phone is reachable"),
    (TimeoutError(), "Phone connection interrupted"),
    (ConnectionRefusedError(), "Phone connection interrupted"),
    (ValueError(), "Check access"),
])
def test_stalled_report_checks_phone_without_replaying_report(monkeypatch, failure, expected):
    client = mcp.Bridge({})
    client.read_only = {"compare_nights"}
    attempts = []

    def request(peer, route, raw, *, response_timeout):
        msg = json.loads(raw)
        attempts.append((msg["method"], response_timeout))
        if msg["method"] == "tools/call":
            raise mcp.ResponseTimeout("private-network-details")
        if failure:
            raise failure
        return json.dumps(dict(jsonrpc="2.0", id=msg["id"], result={})).encode()

    monkeypatch.setattr(mcp, "request", request)
    reply = client.handle(dict(jsonrpc="2.0", id=2, method="tools/call", params={"name": "compare_nights"}))
    assert attempts == [("tools/call", mcp.REPORT_TIMEOUT), ("ping", mcp.DISCOVERY_TIMEOUT)]
    assert reply["id"] == 2 and reply["result"]["isError"]
    message = reply["result"]["content"][0]["text"]
    assert expected in message and "private-network-details" not in message
    assert (f"Report timed out after {mcp.REPORT_TIMEOUT} seconds" in message) == (failure is None)


def test_stalled_write_warns_without_replaying(monkeypatch):
    client = mcp.Bridge({})
    attempts = []

    def send(message):
        attempts.append(message["method"])
        raise mcp.ResponseTimeout()

    monkeypatch.setattr(client, "send", send)
    reply = client.handle(dict(jsonrpc="2.0", id=1, method="tools/call", params={"name": "claim_meal"}))
    assert attempts == ["tools/call"]
    assert "outcome is unknown" in reply["result"]["content"][0]["text"]


@pytest.mark.parametrize("tool,count", [("compare_nights", 2), ("claim_meal", 1), ("unknown", 1)])
def test_link_failure_is_scoped_to_one_request(monkeypatch, tool, count):
    client = mcp.Bridge({})
    client.read_only = {"compare_nights"}
    attempts = []
    monkeypatch.setattr(mcp, "RETRY_DELAY", 0)

    def send(msg):
        attempts.append(msg)
        if msg.get("method") == "ping":
            return dict(jsonrpc="2.0", id=msg["id"], result={})
        raise mcp.http.client.RemoteDisconnected("private-network-details")

    monkeypatch.setattr(client, "send", send)
    reply = client.handle(dict(jsonrpc="2.0", id="first", method="tools/call", params={"name": tool}))
    assert len(attempts) == count
    assert reply["id"] == "first" and reply["result"]["isError"] is True
    assert "private-network-details" not in json.dumps(reply)
    assert client.handle(dict(jsonrpc="2.0", method="notifications/initialized")) is None
    assert client.handle(dict(jsonrpc="2.0", id=2, method="ping"))["result"] == {}


@pytest.mark.parametrize("error", [ValueError("Phone refused request"), mcp.ssl.SSLCertVerificationError("bad pin")])
def test_no_replay_on_refusal_or_pin_error(monkeypatch, error):
    client = mcp.Bridge({})
    attempts = []

    def send(msg):
        attempts.append(msg)
        raise error

    monkeypatch.setattr(client, "send", send)
    reply = client.handle(dict(jsonrpc="2.0", id=0, method="tools/list"))
    assert len(attempts) == 1
    assert reply["id"] == 0 and "error" in reply


def test_retry_rechecks_mac_permission(monkeypatch):
    path = setup.session_path()
    peer = {"clients": ["chatgpt"], "trusted": True, "token": "synthetic"}
    mcp.save_peer(path, peer)
    client = setup.DesktopBridge("chatgpt")
    attempts = []

    def send(self, message):
        attempts.append(message)
        mcp.save_peer(path, dict(peer, clients=[]))
        raise ConnectionResetError

    monkeypatch.setattr(mcp.Bridge, "send", send)
    monkeypatch.setattr(mcp, "RETRY_DELAY", 0)
    with pytest.raises(setup.SetupError):
        client.handle(dict(jsonrpc="2.0", id=2, method="tools/list"))
    assert len(attempts) == 1


def test_subscription_survives_disconnect(monkeypatch):
    client = mcp.Bridge({})
    uri = "bodyreadout://arrivals"
    client.watching[uri] = "before"
    replies = iter([TimeoutError(), {"result": {"contents": [{"text": "after"}]}}])

    def send(msg):
        reply = next(replies)
        if isinstance(reply, Exception):
            raise reply
        return reply

    monkeypatch.setattr(client, "send", send)
    assert list(client.updates()) == []
    assert client.watching[uri] == "before"
    assert list(client.updates()) == [dict(jsonrpc="2.0", method="notifications/resources/updated", params=dict(uri=uri))]


@pytest.mark.parametrize("request_name,expected", [("claim_meal", ["radio"]),
                                                     ("blood_pressure", ["radio", "wifi"])])
def test_bluetooth_drop_after_post_only_replays_reads(monkeypatch, request_name, expected):
    from unittest.mock import MagicMock

    peer = dict(trusted=True, cert="test", host="192.168.0.2", port=1234, token="test")
    client = mcp.Bridge(peer)
    client.read_only = {"blood_pressure"}
    sent = []
    monkeypatch.setattr(mcp, "_radio_retry", 0)
    monkeypatch.setattr(mcp, "RETRY_DELAY", 0)
    monkeypatch.setattr(mcp, "radio_helper", lambda: True)
    monkeypatch.setattr(mcp.ssl, "create_default_context", MagicMock())
    monkeypatch.setattr(mcp, "radio_pipe", MagicMock())
    monkeypatch.setattr(mcp.socket, "create_connection", MagicMock())
    monkeypatch.setattr(mcp, "pinned", MagicMock())

    def connect(*args, **kwargs):
        conn = MagicMock()

        def post(method, path, body, headers):
            sent.append("radio" if headers.get("Host") == "pulse.local" else "wifi")
            if sent[-1] == "radio":
                raise BrokenPipeError()

        conn.request.side_effect = post
        conn.getresponse.return_value.status = 200
        conn.getresponse.return_value.read.return_value = b'{"result":{}}'
        return conn

    monkeypatch.setattr(mcp.http.client, "HTTPSConnection", connect)
    result = client.handle(dict(id=1, method="tools/call", params=dict(name=request_name)))
    assert sent == expected
    assert bool(result["result"].get("isError")) == (request_name == "claim_meal")
