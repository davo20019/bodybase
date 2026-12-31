"""End-to-end desktop link using disposable databases, certificates and generated sessions."""

import hashlib
import io
import json
from pathlib import Path
import secrets
import sqlite3
import ssl
import threading
import time
import uuid

import pytest

from bodyreadout import config, home_delivery as delivery
from bodyreadout.store import Store
import history_exchange as exchange
import phone_link
import phone_receiver
import wifi_receiver


def generated(path, start, kind="bike"):
    store = Store(path)
    try:
        wid = store.start(config.Machine(kind, "generated"), start)
        store.add(wid, start, {"speed_kmh": 12, "heart_rate": 100})
        store.add(wid, start + 10, {"speed_kmh": 13, "vendor_raw": "ab"})
        store.finish(wid, start + 10, {"moving_s": 10, "distance_m": 48})
        with store.db:
            store.db.execute("INSERT INTO recovery VALUES (?,?,?,?)", (wid, 100, 91, 87))
        return wid
    finally:
        store.db.close()


def test_outbox_is_transactional(tmp_path):
    path = tmp_path / "recorder.db"
    dest = tmp_path / "phone.db"
    delivery.initialize(path)
    now = int(time.time())
    generated(path, now - 300)
    payload = delivery.next_session(path)
    assert b"generated" not in payload
    assert delivery.next_session(path) == payload
    receipt = delivery.receive(dest, payload)
    assert delivery.receive(dest, payload) == receipt
    with pytest.raises(ValueError):
        delivery.acknowledge(path, receipt["id"], "wrong")
    for changed in ({"id": str(uuid.uuid4())}, {"end": now}, {"recovery": []}, {"samples": []}):
        with pytest.raises(ValueError):
            delivery.receive(dest, json.dumps(json.loads(payload) | changed).encode())
    assert delivery.next_session(path) == payload
    delivery.acknowledge(path, **dict(uid=receipt["id"], digest=receipt["digest"]))
    assert delivery.next_session(path) is None
    delivery.verify_delivery(path, dest)
    with sqlite3.connect(dest) as db:
        assert db.execute("SELECT count(*) FROM workouts").fetchone() == (1,)
        db.execute("DELETE FROM recovery")
    with pytest.raises(ValueError):
        delivery.verify_delivery(path, dest)
    generated(path, now - 15)
    assert delivery.next_session(path) is None
    with pytest.raises(ValueError):
        delivery.next_session(path, final=True)


def test_backup_failure_preserves_good_copy(tmp_path):
    link = phone_link.Link(tmp_path)
    payload = phone_link.archive.MAGIC + secrets.token_bytes(16)
    digest = hashlib.sha256(payload).hexdigest()
    for _ in range(4):
        link.upload(io.BytesIO(payload), len(payload), digest, False)
    before = set(tmp_path.iterdir())
    assert len(before) == 3
    for invalid in (payload[:-1], payload[:-1] + bytes([payload[-1] ^ 1])):
        with pytest.raises(ValueError):
            link.upload(io.BytesIO(invalid), len(payload), digest, False)
    assert set(tmp_path.iterdir()) == before
    with pytest.raises(ValueError):
        link.upload(io.BytesIO(payload), len(payload), digest, True)


def test_bounded_pairing(tmp_path):
    link = phone_link.Link(tmp_path)
    code = link.invite()
    for _ in range(6):
        with pytest.raises(ValueError):
            link.pair(b"invalid!")
    with pytest.raises(ValueError):
        link.pair(code.encode())
    new = link.invite()
    token = link.pair(new.encode())
    assert link.authorized(token.encode())
    with pytest.raises(ValueError):
        link.pair(new.encode())
    assert not link.authorized(b"invalid")


@pytest.fixture
def transfer(tmp_path, monkeypatch, request):
    monkeypatch.syspath_prepend(str(Path(__file__).parent / "night-phone/app/src/main/python"))
    import phone_host as host
    import desktop_link as client

    desktop = tmp_path / "original"
    tracker = desktop / "tracker"
    home = desktop / "health"
    tracker.mkdir(parents=True)
    home.mkdir()
    now = int(time.time())
    generated(tracker / "workouts.db", now - 1200)
    sample = dict(
        kind="glucose-v2",
        source="manual",
        id=str(uuid.uuid4()),
        at=now * 1000,
        mg_dl=90 + 4,
        revision=0,
        when=None,
    )
    phone_receiver.save(home, sample)
    password = secrets.token_hex(18)
    folder = tracker / "phone-link"
    guided = getattr(request, "param", False)
    version = phone_link.source_version(tracker, home) if guided else None
    phone_link.create(folder, tracker, home, password, transfer_version=version)
    monkeypatch.setattr(phone_link, "data_path", lambda component: home if component == "pulse" else tracker)
    before = exchange.fingerprint(desktop)
    monkeypatch.setattr(host, "root", None)
    monkeypatch.setattr(phone_receiver, "HOME", tmp_path / "phone/history/health")
    monkeypatch.setenv("BODYREADOUT_HOME", str(tmp_path / "phone/history/tracker"))
    monkeypatch.setenv("BODYREADOUT_HEALTH_HOME", str(tmp_path / "phone/history/health"))
    host.start(tmp_path / "phone")
    link = phone_link.Link(folder)
    server, cert = phone_link.server(link, "127.0.0.1", 0)
    monkeypatch.setattr(client, "PORT", server.server_port)
    # Production rejects non-LAN QR addresses. Route the generated test peer to loopback only.
    connect = client.socket.create_connection
    monkeypatch.setattr(
        client.socket, "create_connection", lambda addr, **kw: connect(("127.0.0.1", addr[1]), **kw)
    )
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        pin = link.invite()
        with pytest.raises(ValueError):
            client.pair("203.0.113.5", cert, pin)
        other = wifi_receiver.credentials(tmp_path / "different")[1]
        with pytest.raises(ssl.SSLError):
            client.pair("10.0.0.2", other, pin)
        assert client.pair("10.0.0.2", cert, pin) == ("transfer" if guided else "import")
        yield client, host, link, password, sample
        assert exchange.fingerprint(desktop) == before
    finally:
        server.shutdown()
        server.server_close()
        thread.join()


@pytest.mark.parametrize("transfer", [True], indirect=True)
def test_one_time_transfer(transfer, monkeypatch):
    client, host, link, password, _ = transfer
    assert link.current_snapshot()
    assert client.status() == "transfer"
    peer = client.current()
    with pytest.raises(ValueError):
        client.request(peer, "next")
    original = client.request

    def lost(peer, action, *args, **kwargs):
        result = original(peer, action, *args, **kwargs)
        if action == "adopt":
            raise OSError("Lost receipt")
        return result

    updates = []

    def progress(stage, percent):
        updates.append((stage, percent))

    with monkeypatch.context() as m:
        m.setattr(client, "request", lost)
        with pytest.raises(OSError):
            client.migrate(password, progress)
    assert list(dict.fromkeys(stage for stage, _ in updates)) == ["download", "restore", "confirm"]
    for stage in ("download", "restore"):
        values = [percent for phase, percent in updates if phase == stage]
        assert values == sorted(set(values))
        assert values[0] == 0 and values[-1] == 100
    assert client.status() == "transfer"
    updates.clear()
    client.migrate(password, progress)
    assert updates == [("confirm", -1)]
    assert client.status() == "transferred"
    assert exchange.fingerprint(host.root) == exchange.fingerprint(link.folder.parent.parent)
    with pytest.raises(ValueError):
        client.request(peer, "next")
    client.disconnect()
    assert client.status() == "unpaired"
    answers = iter(["", "DONE"])
    monkeypatch.setattr("builtins.input", lambda _: next(answers))
    phone_link.guide_transfer(link, None, None)
    assert not link.authorized(peer["token"].encode())
    assert (link.folder / "adopted").is_file()
    assert (link.folder / "start.brh").is_file()


@pytest.mark.parametrize("transfer", [True], indirect=True)
def test_one_time_transfer_rejects_a_stale_snapshot(transfer):
    client, _, link, password, _ = transfer
    original = link.folder.parent / "morning-notes.csv"
    original.write_text("generated")
    try:
        with pytest.raises(ValueError):
            client.migrate(password)
        assert client.status() == "transfer"
        assert not (link.folder / "adopted").exists()
    finally:
        original.unlink()


def test_migrate_retry_reconnect_and_rollback(transfer, monkeypatch):
    client, host, link, password, sample = transfer
    from cryptography.exceptions import InvalidTag

    stages = []
    with pytest.raises(InvalidTag):
        client.migrate(password + "wrong", lambda stage, percent: stages.append(stage))
    assert "restore" in stages and "confirm" not in stages
    original = client.request

    def lost(peer, action, *args, **kw):
        reply = original(peer, action, *args, **kw)
        if action in {"adopt", "ack"}:
            raise OSError("receipt lost")
        return reply

    with monkeypatch.context() as m:
        m.setattr(client, "request", lost)
        with pytest.raises(OSError):
            client.migrate(password)
    client.migrate(password)
    assert client.status() == "linked"
    generated(link.db, int(time.time()) - 500)
    with monkeypatch.context() as m:
        m.setattr(client, "request", lost)
        with pytest.raises(OSError):
            client.run("sync")
    client.run("sync")
    key = secrets.token_hex(18)
    client.run("backup", key)
    assert len(list(link.folder.glob("backup-*.brh"))) == 1
    host.save(json.dumps(sample | dict(revision=1, when="fasting")))
    generated(host.db, int(time.time()) - 300, "treadmill")
    with pytest.raises(ValueError):
        client.run("return", key)
    link.returning = True
    code = client.run("return", key)
    assert code == phone_link.file_digest(link.folder / "return.brh")[:12]
    tracker = link.folder.parent
    with pytest.raises(InvalidTag):
        phone_link.rollback(link.folder, tracker, tracker.parent / "health", key + "wrong", password)
    assert not (link.folder / "desktop").exists()
    phone_link.rollback(link.folder, tracker, tracker.parent / "health", key, password)
    dest = link.folder / "desktop"
    assert exchange.fingerprint(dest) == exchange.fingerprint(host.root)
    with sqlite3.connect(exchange.db_path(dest)) as db:
        assert db.execute("SELECT count(*) FROM workouts").fetchone() == (3,)
    assert json.loads(next((dest / "health/glucose").glob("*.json")).read_bytes())["revision"] == 1
    assert client.status() == "paused"
    assert host.desktop("code") == code
    with pytest.raises(ValueError):
        host.save(json.dumps(sample | dict(revision=2, when="bedtime")))
    with pytest.raises(ValueError):
        client.resume()


def test_cancel_after_pause_preserves_queued_writes(transfer):
    client, host, link, password, sample = transfer
    client.migrate(password)
    link.returning = True
    client.run("return", password)
    (link.folder / "return.brh").rename(link.folder / "cancelled.brh")
    client.resume()
    host.save(json.dumps(sample | dict(revision=1, when="bedtime")))
    client.disconnect()
    assert client.status() == "unpaired"


def test_migration_refuses_nonempty_phone(transfer):
    client, host, link, password, sample = transfer
    host.save(json.dumps(sample | dict(id=str(uuid.uuid4()))))
    before = exchange.fingerprint(host.root)
    with pytest.raises(ValueError):
        client.migrate(password)
    assert exchange.fingerprint(host.root) == before


def test_assignments_and_retired_profile(tmp_path, monkeypatch):
    from bodyreadout.service import Service

    tracker = tmp_path / "tracker"
    tracker.mkdir()
    (tracker / "config.toml").write_text(
        '[[machines]]\nkind="bike"\nname="generated-bike"\n[[machines]]\nkind="rower"\nname="generated-rower"\n'
    )
    folder = tracker / "phone-link"
    phone_link.create(folder, tracker, tmp_path / "health")
    settings, pool, assigned = phone_link.selected(folder, tracker)
    assert not assigned
    assert len(Service(settings, tracker / "workouts.db").monitors) == 2
    answers = iter(["2", "ASSIGN"])
    monkeypatch.setattr("builtins.input", lambda _: next(answers))
    phone_link.assign(folder, tracker)
    _, _, assigned = phone_link.selected(folder, tracker)
    assert [pool[key].machine.kind for key in assigned] == ["rower"]
    (folder / "adopted").write_text("verified")
    assert not Service(settings, tracker / "workouts.db").monitors
    assert len(Service(settings, tmp_path / "workouts.db").monitors) == 2


def test_phone_only_does_not_copy_existing_desktop(tmp_path):
    folder = tmp_path / "phone-link"
    phone_link.create(folder, tmp_path, tmp_path / "unused")
    assert not (folder / "start.brh").exists()
    phone = tmp_path / "phone"
    (phone / "tracker").mkdir(parents=True)
    (phone / "health").mkdir()
    generated(exchange.db_path(phone), int(time.time()) - 800)
    password = secrets.token_hex(16)
    with (folder / "return.brh").open("wb") as f:
        phone_link.archive.export(phone / "health", exchange.db_path(phone), f, password)
    phone_link.rollback(folder, tmp_path, tmp_path / "unused", password)
    assert exchange.fingerprint(folder / "desktop") == exchange.fingerprint(phone)


def test_restored_cli_reads_new_profile(tmp_path):
    import os
    import subprocess
    import sys

    tracker = tmp_path / "tracker"
    folder = tracker / "phone-link"
    desktop = folder / "desktop"
    (desktop / "tracker").mkdir(parents=True)
    (desktop / "health").mkdir()
    generated(exchange.db_path(desktop), int(time.time()) - 720)
    env = dict(
        os.environ, BODYREADOUT_HOME=str(tracker), BODYREADOUT_HEALTH_HOME=str(tmp_path / "original-health")
    )
    result = subprocess.run(
        [sys.executable, phone_link.__file__, "desktop", "list"],
        env=env,
        capture_output=True,
        timeout=15,
        check=True,
    )
    assert result.stdout.strip() and not (tracker / "workouts.db").exists()


def test_offline_recorder_restart_and_delivery(tmp_path, monkeypatch):
    import asyncio
    from bodyreadout import ble

    tracker = tmp_path / "original"
    tracker.mkdir()
    (tracker / "config.toml").write_text(
        '[[machines]]\nkind="bike"\nname="generated"\n[[machines]]\nkind="rower"\nname="other"\n'
    )
    folder = tracker / "phone-link"
    phone_link.create(folder, tracker, tmp_path / "unused")
    _, pool, _ = phone_link.selected(folder, tracker)
    phone_link.publish(folder / "assigned.json", json.dumps([next(iter(pool))]).encode())
    start = int(time.time()) - 600
    seen = []

    async def exercise():
        ready = asyncio.Event()

        async def simulate(monitor):
            seen.append(monitor.machine.kind)
            if len(seen) == 1:
                for i in range(40):
                    monitor.on_reading(monitor.machine, start + i, dict(speed_kmh=15, cadence_rpm=60))
            ready.set()
            await asyncio.Event().wait()

        monkeypatch.setattr(ble.Monitor, "run", simulate)
        for _ in range(2):
            ready.clear()
            job = asyncio.create_task(phone_link.record(folder, tracker))
            try:
                await asyncio.wait_for(ready.wait(), 3)
            finally:
                job.cancel()
                with pytest.raises(asyncio.CancelledError):
                    await job

    asyncio.run(exercise())
    assert seen == ["bike", "bike"]
    packet = delivery.next_session(folder / "recorder.db")
    assert len(json.loads(packet)["samples"]) == 40
    receipt = delivery.receive(tmp_path / "phone.db", packet)
    delivery.acknowledge(folder / "recorder.db", receipt["id"], receipt["digest"])
    delivery.verify_delivery(folder / "recorder.db", tmp_path / "phone.db")


def test_guided_pairing_renews_expired_code(tmp_path, monkeypatch):
    link = phone_link.Link(tmp_path)
    previews = []

    def show(command):
        from subprocess import CompletedProcess

        assert command[:3] == ["/usr/bin/open", "-a", "Preview"]
        assert Path(command[3]).read_bytes().startswith(b"\x89PNG")
        previews.append(command[3])
        return CompletedProcess(command, 0)

    def answer(prompt):
        if "after pairing" in prompt:
            if len(previews) == 1:
                link.expiry = time.monotonic() - 1
                with pytest.raises(ValueError):
                    link.pair(link.code.encode())
            else:
                link.pair(link.code.encode())
            return ""
        if "Dashboard" in prompt:
            (tmp_path / "adopted").write_text("generated receipt")
            return ""
        assert "DONE" in prompt
        return "DONE"

    monkeypatch.setattr(phone_link.subprocess, "run", show)
    monkeypatch.setattr("builtins.input", answer)
    phone_link.guide_transfer(link, "10.0.0.2", "generated")
    assert len(previews) == 2 and not (tmp_path / "peer").exists()


def test_migration_waits_for_recovery_and_real_tracker_lock(tmp_path, monkeypatch):
    path = tmp_path / "workouts.db"
    start = int(time.time()) - 40
    generated(path, start)
    prompts = []
    closed = []
    monkeypatch.setattr(phone_link, "quit_mac_apps", lambda: closed.append(True) or (lambda: True))
    monkeypatch.setattr(phone_link.time, "sleep", lambda _: None)
    with (tmp_path / "tracker.lock").open("a+b") as tracker, (tmp_path / "tracker.lock").open("a+b") as guard:
        phone_link.lock(tracker, wait=False)

        def answer(prompt):
            prompts.append(prompt)
            if len(prompts) == 1:
                assert "recovery" in prompt and not closed
                with sqlite3.connect(path) as db:
                    db.execute("UPDATE workouts SET ended_at=?", (start - 600,))
            elif len(prompts) == 2:
                assert "Quit" in prompt and closed and not tracker.closed
                tracker.close()
            else:
                pytest.fail("Tracker lock was not retried")
            return ""

        monkeypatch.setattr("builtins.input", answer)
        phone_link.wait_for_tracker(tmp_path, guard)
        assert len(prompts) == 2
        with (tmp_path / "tracker.lock").open("a+b") as competing, pytest.raises(BlockingIOError):
            phone_link.lock(competing, wait=False)


def test_mac_window_follows_phone_receipt(tmp_path, monkeypatch):
    import desktop_transfer

    link = phone_link.Link(tmp_path)
    stages = []
    inputs = iter([{"action": "renew"}, {"action": "finish"}])

    def notify(stage, **data):
        stages.append(stage)
        if stage == "scan":
            assert data["image"] and data["code"] == link.code
            if len(stages) == 1:
                link.expiry = 0
            else:
                link.pair(link.code.encode())
        elif stage == "import":
            assert (tmp_path / "peer").is_file()
            assert not (tmp_path / "adopted").exists()
            phone_link.publish(tmp_path / "adopted", b"generated")

    def available(*args):
        return ([True] if stages[-1] in {"expired", "verify"} else [], [], [])

    monkeypatch.setattr(desktop_transfer, "send", notify)
    monkeypatch.setattr(desktop_transfer.select, "select", available)
    monkeypatch.setattr(desktop_transfer, "read", lambda: next(inputs))
    desktop_transfer.guide(link, "10.0.0.2", "generated")
    assert stages == ["scan", "expired", "scan", "import", "verify", "done"]
    assert not (tmp_path / "peer").exists()
