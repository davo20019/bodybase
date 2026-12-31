"""Android entry points. Select private roots before importing any desktop reader."""
import json
import os
from pathlib import Path
import threading
import time

lock = threading.RLock()
root = None
viewer = None
report_job = None


def start(directory):
    global root, home, db
    with lock:
        target = Path(directory).resolve() / "history"
        if root is not None:
            if root != target:
                raise ValueError("Cannot switch active storage")
            return
        home = target / "health"
        db = target / "tracker" / "workouts.db"
        os.environ["BODYREADOUT_HEALTH_HOME"] = str(home)
        os.environ["BODYREADOUT_HOME"] = str(db.parent)
        resume_transfer(target)
        from pulse_insights.platform_io import private_dir
        from bodyreadout.store import Store
        import phone_receiver
        if phone_receiver.HOME != home:
            raise RuntimeError("Unexpected active storage")
        private_dir(home)
        private_dir(db.parent)
        Store(db).db.close()
        phone_receiver.replay.clean(home)
        root = target


def save(text):
    import phone_receiver
    with lock:
        if (root.parent/"return-paused").exists():
            raise ValueError("Resume before importing queued records")
        obj = json.loads(text)
        if obj.get("kind") == "measurement-v1":
            from device_profiles import save_observation
            return save_observation(home, obj)
        if obj.get("kind") == "portable-workout-v1":
            from bodyreadout import portable, config
            return portable.receive(db, obj, config.load().weight_kg, local_journal=True)
        context = obj.pop("context", None) if obj.get("kind") == "pressure-v1" else None
        phone_receiver.save(home, obj)
        if context is not None:
            import pressure
            pressure.save_context(home, obj, context)


def history():
    from bodyreadout import glucose_history
    with lock:
        return json.dumps(glucose_history.history(home, db), allow_nan=False)


def latest():
    from reading_store import latest
    return json.dumps(latest(home))


def last_night(now=None):
    """The night that ended today, from records already saved here. Empty when none was measured."""
    from datetime import datetime, timedelta
    from bodyreadout import night, phone_use
    today = datetime.fromtimestamp(time.time() if now is None else now).date()
    row = next(iter(night.nights(1, home / "sessions")), {})
    if row.get("night_of") != (today - timedelta(days=1)).isoformat():
        row = {}
    asleep = row.get("asleep_minutes")
    if asleep is None:
        span = phone_use.sleeps(home, db).get(today.isoformat())
        if span:
            stages = night._stages(home, span[0] / 1000, span[1] / 1000)[0]
            asleep = round(sum(b - a for a, b, name in stages if name not in ("awake", "unknown")) / 60) or None
    if asleep is None:
        from bodyreadout import queries
        with lock:
            days = {row["date"]: row.get("slept_hours") for row in queries.sleep_and_recovery(2)["nights"]}
        asleep = round(days.get(today.isoformat()) * 60) if days.get(today.isoformat()) else None
    ring, summary = row.get("ring") or {}, row.get("oxygen_summary") or {}
    oxygen = ring.get("average")
    for source in ("intervals", "individual"):
        if oxygen is None:
            oxygen = (summary.get(source) or {}).get("average_pct")
    found = dict(asleep=asleep, pulse=row.get("pulse_median"), oxygen=oxygen, snoring=row.get("snoring_minutes"))
    found = {key: value for key, value in found.items() if value is not None}
    return json.dumps(found, allow_nan=False) if found else ""


def report_answer(code, unit="kg"):
    """No question, model prose or arbitrary reader arguments cross this boundary."""
    from bodyreadout.ask_reports import answer
    with lock:
        return json.dumps(answer(code, unit), allow_nan=False)


def ask_route(question):
    from ask_route import prompt
    return prompt(question)


def ask_instructions():
    from bodyreadout.ask_tools import instructions
    return instructions()


def ask_plan(raw, question, previous):
    from bodyreadout.ask_tools import resolve
    return resolve(raw, question, previous)


def ask_data(plan, unit, explain=""):
    from bodyreadout.ask_tools import answer
    # Only the validated operation, fields and time range reach the readers.
    with lock:
        result = answer(plan, unit, explain=explain=="explain")
        return json.dumps(result, allow_nan=False) if result else ""


def reports():
    global report_job
    from dashboard import PhoneRefresh
    if report_job is None:
        report_job = PhoneRefresh(home)
    return report_job


def refreshing():
    return report_job is not None and report_job.running()


def dashboard(section=""):
    global viewer
    with lock:
        if viewer is None:
            if section:
                import secrets
                from bodyreadout import config, web
                if section not in ("history", "strength", "routes", "tv"):
                    raise ValueError
                prefix = "/" + secrets.token_urlsafe(32) + "/"
                server = web.make_server(db, config.load(), 0, phone_prefix=prefix, display_only=section == "tv")
                url = f"http://127.0.0.1:{server.server_port}{prefix}{section}"
            else:
                import review
                server, url = review.server(home, phone=True, refresh=reports())
            threading.Thread(target=server.serve_forever, args=(0.05,), daemon=True).start()
            viewer = server, url
        return viewer[1]


def close_dashboard():
    global viewer
    with lock:
        if viewer:
            viewer[0].shutdown()
            viewer[0].server_close()
            viewer = None


mcp = None
trusted = None
radio = None
paused_clients = None


def trust_file():
    return root.parent / "assistant-trust.json"


def trusted_status():
    import local_mcp
    with lock:
        if not trust_file().is_file():
            return ""
        saved = json.loads(trust_file().read_text())
        info = dict(event_reports=list(local_mcp.pending_events(saved).values()),
                    groups=saved["groups"], revision=saved.get("revision", ""), endpoint="", requests=0, last=0,
                    activity=paused_clients or dict(updated=0, clients=[]))
        active = trusted or radio
        if active:
            with active.grant.lock:
                info.update(endpoint=trusted.authority if trusted else "", requests=active.grant.requests,
                            last=active.grant.last_access, activity=active.grant.activity.snapshot())
        return json.dumps(info)


def enable_event_reports(revision):
    """Local confirmation applies to this revision and just the listed read-only reports."""
    with lock:
        saved = json.loads(trust_file().read_text())
        return update_trusted(revision, ",".join(saved["groups"]),
                              ",".join(saved.get("confirmed_actions", [])), events=True)


def update_trusted(revision, choices, confirmed="", *, events=False):
    """Local Android UI only. Preserve the pairing, endpoint and paused state."""
    import local_mcp
    import tempfile
    from contextlib import nullcontext
    from pulse_insights.platform_io import sync_dir
    with lock:
        path = trust_file()
        if (path.is_symlink() or (root.parent / "return-paused").exists()
                or (mcp and mcp.grant.trusted)):
            raise ValueError("Finish pairing or transfer first")
        saved = json.loads(path.read_text())
        if saved.get("revision", "") != revision:
            raise ValueError("Permissions changed. Open them again.")
        if events:
            pending = local_mcp.pending_events(saved)
            if not pending or choices.split(",") != saved["groups"]:
                raise ValueError("Check event permissions")
            saved = dict(saved, tools=[*saved["tools"], *pending])
        grant, updated = local_mcp.TrustedGrant.edited(
            path, saved, choices.split(","), confirmed.split(",") if confirmed else [])
        # Persist before publishing. A failed write leaves the old grant in effect.
        previous = (trusted or radio).grant if (trusted or radio) else None
        with tempfile.NamedTemporaryFile(dir=path.parent, mode="w", delete=False) as tmp:
            try:
                json.dump(updated, tmp)
                tmp.flush()
                os.fsync(tmp.fileno())
                tmp.close()
                with previous.lock if previous else nullcontext():
                    os.replace(tmp.name, path)
                    if previous:
                        grant.requests, grant.last_access = previous.requests, previous.last_access
                        grant.activity = previous.activity
                        previous.token = None
                        for server in (trusted, radio):
                            if server:
                                server.grant = grant
                    sync_dir(path.parent)
            finally:
                Path(tmp.name).unlink(missing_ok=True)


def resume_radio():
    """Local TLS endpoint for the Android Bluetooth relay. No pairing over radio."""
    global radio
    import local_mcp
    with lock:
        saved = json.loads(trust_file().read_text())
        if (root.parent / "return-paused").exists():
            raise ValueError("Return in progress")
        if not radio:
            grant = trusted.grant if trusted else local_mcp.TrustedGrant(saved["groups"], trust_file(), saved)
            radio = local_mcp.radio_server(root.parent / "trusted-mcp", grant)
        return radio.server_port


def resume_trusted(ip):
    import local_mcp
    global trusted
    with lock:
        saved = json.loads(trust_file().read_text())
        if (root.parent / "return-paused").exists():
            raise ValueError("Return in progress")
        if trusted and trusted.server_address[0] == ip:
            return
        pause_wifi()
        grant = radio.grant if radio else local_mcp.TrustedGrant(saved["groups"], trust_file(), saved)
        trusted, _ = local_mcp.listen(ip, root.parent / "trusted-mcp", grant, saved["port"])


def pause_wifi():
    global trusted
    with lock:
        if not radio:
            pause_trusted()
        elif trusted:
            # Keep the other listener's grant alive, invalidate this route only.
            trusted.disconnect()
            trusted = None


def pause_trusted():
    global trusted, radio, paused_clients
    with lock:
        for server in (trusted, radio):
            if server:
                server.revoke()
                paused_clients = server.grant.activity.snapshot(online=False)
        trusted = radio = None


def revoke_trusted():
    from pulse_insights.platform_io import sync_dir
    global paused_clients
    with lock:
        if mcp and mcp.grant.trusted:
            close_mcp()
        pause_trusted()
        paused_clients = None
        trust_file().unlink(missing_ok=True)
        sync_dir(root.parent)


def maintenance():
    import replay
    with lock:
        replay.clean(home)
        job = reports()
        thread = job.start()
    # Do not block dashboard startup, local saves or the watch while processing older nights.
    thread.join()
    if job.status["state"] == "failed":
        raise RuntimeError("Night report refresh failed")


def open_mcp(ip, choices):
    if "sleep" in choices.removeprefix("trust:").split(","):
        maintenance()
    with lock:
        return _open_mcp(ip, choices)


def _open_mcp(ip, choices):
    import local_mcp
    global mcp
    close_mcp()
    if choices == "display":
        from display_link import DisplayGrant
        grant = DisplayGrant(db)
        folder = root.parent / "display"
    elif choices.startswith("trust:"):
        if trust_file().exists():
            raise ValueError("Revoke the previous computer first")
        grant = local_mcp.TrustedGrant(choices[6:].split(","), trust_file())
        folder = root.parent / "trusted-mcp"
    else:
        grant = local_mcp.Grant(choices.split(","))
        folder = root.parent / "mcp"
    mcp, details = local_mcp.listen(ip, folder, grant)
    return details


def access_status():
    global mcp, trusted
    with lock:
        if mcp and mcp.grant.trusted and mcp.grant.token:
            trusted, mcp = mcp, None
            return "trusted"
        return _access_status()


def _access_status():
    server = mcp
    if server:
        grant = server.grant
        with grant.lock:
            if grant.token:
                return json.dumps(dict(requests=grant.requests, last=grant.last_access,
                                       activity=grant.activity.snapshot()))
            if not grant.attempts or time.monotonic() >= grant.pair_until:
                return "expired"
    return ""


def close_mcp():
    global mcp
    with lock:
        if mcp:
            mcp.revoke()
            mcp = None


def backup(fd, password):
    import phone_archive
    with lock, os.fdopen(os.dup(int(fd)), "wb") as stream:
        if watch or viewer or mcp:
            raise ValueError("Close receivers and viewers before backup")
        return phone_archive.export(home, db, stream, password)


def verify(fd, password):
    import phone_archive
    with os.fdopen(os.dup(int(fd)), "rb") as stream:
        return phone_archive.verify(stream, password, root.parent)


def recover(fd, password, *, receipt=None, progress=None):
    import phone_archive
    import sqlite3
    from contextlib import closing
    with lock, os.fdopen(os.dup(int(fd)), "rb") as stream:
        if viewer or mcp or trusted or radio or watch or refreshing() or any(p.is_file() for p in home.rglob("*")):
            raise ValueError("Restore needs an empty installation")
        with closing(sqlite3.connect(db)) as conn:
            for (table,) in conn.execute("SELECT name FROM sqlite_master WHERE type='table'"):
                if conn.execute('SELECT 1 FROM "' + table.replace('"','""') + '" LIMIT 1').fetchone():
                    raise ValueError("History exists")
        # Use a sibling so a failed restore leaves the current roots untouched.
        import tempfile
        with tempfile.TemporaryDirectory(dir=root.parent) as directory:
            staged = Path(directory) / "new"
            count = phone_archive.restore(stream, password, staged, progress=progress)
            config = db.parent/"config.toml"
            if config.exists() and phone_archive.settings(config.read_bytes()) != phone_archive.settings(b""):
                raise ValueError("Training preferences already set")
            if receipt is not None:
                from pulse_insights.platform_io import sync_dir
                with (staged/"tracker/migration-receipt").open("x") as marker:
                    marker.write(receipt)
                    marker.flush()
                    os.fsync(marker.fileno())
                sync_dir(staged/"tracker")
            install_history(staged)
        return count


watch = None


def revoke_watch():
    """Invalidate every watch invitation and outstanding command for this receiver."""
    from pulse_insights.platform_io import sync_dir
    with lock:
        if watch:
            raise ValueError("Stop receiving first")
        (home / "watch.token").unlink(missing_ok=True)
        (home / "receiver.pem").unlink(missing_ok=True)
        sync_dir(home)


def watch_link(ip):
    from local_mcp import private_ip
    import wifi_receiver
    with lock:
        _, cert, token = wifi_receiver.credentials(home)
        return "\n".join((private_ip(ip), cert, token))


def command(action):
    import night_bridge
    return night_bridge.ticket(home, action).decode().strip()


def watch_strength(request):
    from bodyreadout import config, strength
    with lock:
        if (root.parent/"return-paused").exists():
            return {"status": "inactive"}
        strength.spare(config.load().avoid)
        return strength.watch_request(db, request)


class _PhoneLinks:
    """Keep one workout and event loop while the trusted LAN comes and goes."""
    lan = None

    def attach(self, server, handle, context):
        self.port = server.sockets[0].getsockname()[1]
        self.handle = handle
        self.context = context
        self.clients = set()

    async def bind(self, ip):
        import asyncio
        import wifi_receiver
        from local_mcp import private_ip
        if self.lan:
            self.lan.close()
            for writer in self.clients.copy():
                writer.close()
            self.lan = None
        if not ip:
            return

        async def accept(reader, writer):
            # Reject handshakes which completed after their network was dropped.
            if self.lan is not server:
                writer.close()
                return
            self.clients.add(writer)
            try:
                await self.handle(reader, writer)
            finally:
                self.clients.discard(writer)

        server = await asyncio.start_server(accept, private_ip(ip), wifi_receiver.PORT,
                                            ssl=self.context, ssl_handshake_timeout=5,
                                            limit=256, start_serving=False)
        self.lan = server
        await server.start_serving()


def watch_wifi(ip):
    import asyncio
    loop, _, _, links = watch
    asyncio.run_coroutine_threadsafe(links.bind(ip), loop).result(5)


def watch_start(ip, listener=None):
    import asyncio
    import wifi_receiver
    global watch
    watch_stop()
    links = None
    if ip:
        _, _, token = watch_link(ip).splitlines()
    else:
        # Only the Bluetooth bridge dials this ephemeral loopback socket.
        # Wi-Fi remains opt-in and scoped to the original private network.
        with lock:
            _, _, token = wifi_receiver.credentials(home)
        links = _PhoneLinks()
        ip = "127.0.0.1"
    ready = threading.Event()
    def listening(state):
        global workout
        workout = state
        ready.set()

    with lock:
        refresh = reports()

    def watch_event(event):
        if event == "night_final":
            refresh.start(changed=True)
        if listener is not None:
            listener.watchEvent(event)

    live = getattr(listener, "livePulse", None)
    loop = asyncio.new_event_loop()
    task = loop.create_task(wifi_receiver.serve(ip, home/"receiver.pem", token, home=home,
                                               **({"port": 0, "phone_links": links} if links else {}),
                                               ready=listening, monitor_workouts=False, strength_event=watch_strength,
                                               consume=(lambda bpm: live(bpm or 0)) if live else None,
                                               day_pulse=getattr(listener, "dayPulse", None),
                                               workout_display=getattr(listener, "workoutDisplay", None),
                                               watch_event=watch_event,
                                               sleep_event=listener.sleepEvent if listener is not None else None))

    def run():
        asyncio.set_event_loop(loop)
        try:
            loop.run_until_complete(task)
        except (asyncio.CancelledError, OSError):
            pass
        finally:
            ready.set()
            pending = asyncio.all_tasks(loop)
            for t in pending:
                t.cancel()
            if pending:
                loop.run_until_complete(asyncio.gather(*pending, return_exceptions=True))
            loop.run_until_complete(loop.shutdown_asyncgens())
            loop.run_until_complete(loop.shutdown_default_executor())
            loop.close()

    thread = threading.Thread(target=run, daemon=True)
    watch = (loop, task, thread, links)
    thread.start()
    if not ready.wait(5) or task.done():
        watch_stop()
        raise OSError("Receiver unavailable")
    return links.port if links else None


def watch_stop():
    global watch, workout
    workout = None
    if watch:
        loop, task, thread, _ = watch
        if not task.done():
            loop.call_soon_threadsafe(task.cancel)
        thread.join()
        watch = None


workout = None


def cuff_ticket(at):
    import pressure
    with lock:
        key = home / "watch.token"
        if (root.parent / "return-paused").exists() or not key.is_file() or key.is_symlink():
            return ""
        return pressure.ecg_ticket(home, int(at), time.time_ns() // 1000000, key.read_text().strip())


def workout_ticket(action, identifier):
    import workout_live
    if not watch or not workout:
        raise ValueError("Receiver unavailable")
    state = workout
    timestamp = time.time_ns() // 1_000_000
    result = workout_live.ticket(state.token, action, identifier, timestamp)
    def update():
        if action == "start":
            state.key = identifier
            state.active = True
            state.failed = state.received = False
            state.sent = time.monotonic()
        elif identifier == state.key:
            state.active = False
    watch[0].call_soon_threadsafe(update)
    return result


def pulse():
    from bodyreadout import watch as sensor
    value = sensor.live_pulse()
    if workout and workout.active and workout.received and value and 0 <= time.time()-value[0] <= 5:
        return f"{round(value[0]*1000)},{value[1]}"
    return ""


# Only the last two projected frames, so a concurrent reader can finish matching
# the previous frame. The completed journal separately retains source changes.
_pulse_frames = ()
_pulse_sources = {"polar_h10", "bluetooth", "watch", "machine"}


def _note_source(workout_id, row, source, preferred, age):
    global _pulse_frames
    stamp = round(row["t"] * 1000)
    if (preferred not in _pulse_sources or source not in _pulse_sources | {"none"}
            or (source == "none") != (row["heart_rate"] is None)
            or not isinstance(age, str) or not age.isascii() or not age.isdigit()
            or len(age) > 4 or int(age) > 5000):
        _pulse_frames = ()
        return
    previous = _pulse_frames[-1] if _pulse_frames and _pulse_frames[-1][0] == workout_id else None
    change = None
    preferred_at = None
    if previous:
        prior = previous[2]
        if prior["preferred"] == preferred:
            preferred_at = prior["preferred_last_used_ms"]
        change = prior["last_change"]
        if prior["source"] != source:
            change = dict(previous=prior["source"], current=source, timestamp_ms=stamp)
    at = stamp - int(age) if source != "none" else None
    info = dict(source=source, preferred=preferred,
                fallback_from=preferred if source not in ("none", preferred) else None,
                preferred_last_used_ms=at if source == preferred else preferred_at,
                timestamp_ms=at, last_change=change)
    _pulse_frames = ((previous,) if previous else ()) + ((workout_id, stamp, info),)


def pulse_source(workout_id, sample_ms, now_ms):
    for wid, stamp, info in _pulse_frames:
        if wid == workout_id and stamp == sample_ms:
            at = info["timestamp_ms"]
            age = now_ms-at if at is not None and now_ms >= stamp else None
            return dict(info, age_ms=age, fresh=age is not None and age <= 5000)
    return None


def project(identifier, kind, sample, source=None, preferred=None, age=None):
    """Update the disposable live view. The fsynced Android journal survives a crash."""
    import sqlite3
    from contextlib import closing
    from bodyreadout import portable, store, live, coach
    doc = dict(kind=portable.KIND, id=identifier, machine=kind, samples=[json.loads(sample)])
    row, = portable.decode(doc, trim=False)
    name = "journal-" + identifier
    with lock, closing(sqlite3.connect(db)) as conn, conn:
        conn.row_factory = sqlite3.Row
        conn.execute("BEGIN IMMEDIATE")
        existing = conn.execute("SELECT id, started_at FROM workouts WHERE machine=? AND ended_at IS NULL",
                                (name,)).fetchone()
        if existing:
            wid, started = existing
        else:
            started = row["t"]
            wid = conn.execute("INSERT INTO workouts(machine,kind,started_at) VALUES (?,?,?)",
                               (name, kind, started)).lastrowid
        inserted = conn.execute(f"INSERT OR IGNORE INTO samples(workout_id,t,{','.join(store.SAMPLE)}) "
                                f"VALUES (?,?{',?'*len(store.SAMPLE)})", (wid, row["t"], *(row[k] for k in store.SAMPLE)))
        if inserted.rowcount:
            _note_source(f"{wid}-{int(started)}", row, source, preferred, age)
        now = time.time()
        if int(row["t"]) % 5 == 0:
            current = live.current(conn, now)
            return (coach.line(current, now) or "") if current else ""
        return None


def resume_transfer(target):
    """Both directory moves are local. Recover an interrupted switch before opening SQLite."""
    import shutil
    from pulse_insights.platform_io import sync_dir
    previous = target.parent / "previous-history"
    if not previous.exists():
        return
    if not target.exists():
        previous.rename(target)
        sync_dir(target.parent)
    else:
        shutil.rmtree(previous)


def install_history(staged):
    from pulse_insights.platform_io import sync_dir
    from bodyreadout.store import Store
    Store(staged/"tracker/workouts.db").db.close()
    sync_dir(staged/"tracker")
    sync_dir(staged/"health")
    sync_dir(staged)
    resume_transfer(root)
    previous = root.parent/"previous-history"
    root.rename(previous)
    try:
        sync_dir(root.parent)
        staged.rename(root)
    except BaseException:
        previous.rename(root)
        sync_dir(root.parent)
        raise
    sync_dir(root.parent)
    resume_transfer(root)


def reconcile(fd, password):
    """Only activate an exchange built from the exact current history."""
    import history_exchange as exchange
    import phone_archive
    import tempfile
    import shutil
    from pulse_insights.meal_store import active
    with lock, os.fdopen(os.dup(int(fd)), "rb") as stream:
        if watch or viewer or mcp or trusted or radio or refreshing() or any(active(f) for f in (home/"meals").glob("*") if f.is_dir()):
            raise ValueError("Finish recording, sharing and meal review first")
        with tempfile.TemporaryDirectory(dir=root.parent) as directory:
            staged = Path(directory) / "incoming"
            count = phone_archive.restore(stream, password, staged)
            # Never replace files an older build cannot classify or transfer.
            for path in home.rglob("*"):
                if not path.is_file():
                    continue
                name = path.relative_to(home).as_posix()
                if (not phone_archive.allowed(name) and not name.startswith("reports/")
                        and name not in ("receiver.pem","watch.token","live-pulse.json","private/replay.key")
                        and not name.endswith("/claim.json")):
                    raise ValueError("Unknown local file. Preserve the original and review before switching")
            parents = json.loads((staged/"tracker/parents.json").read_bytes())
            if (not isinstance(parents,list) or len(parents)!=2 or
                    exchange.fingerprint(root) not in parents):
                raise ValueError("Changed history. Export again before reconciling")
            # Already-paired watches stay paired on this same handset. Keys never enter archives.
            for name in ("receiver.pem","watch.token"):
                key = home/name
                if key.is_file() and not key.is_symlink():
                    shutil.copy2(key,staged/"health"/name)
            install_history(staged)
            return count


def import_ring(fd, name):
    """Use the existing O2Ring-S reader. Keep the filename's clock, never infer an offset."""
    import phone_receiver
    with os.fdopen(os.dup(int(fd)), "rb") as stream:
        data = stream.read(phone_receiver.RING_LIMIT + 1)
    with lock:
        return phone_receiver.store_ring(home, name, data)


def ring_sample(at, oxygen, pulse):
    import phone_receiver
    with lock:
        if (root.parent / "return-paused").exists():
            raise ValueError("History paused")
        phone_receiver.store_ring_sample(home, int(at), int(oxygen) if oxygen else None,
                                        int(pulse) if pulse else None)


def cuff_ring_comparison(offset):
    from bodyreadout import cardiac
    result = cardiac.cuff_ring_comparison(int(offset))
    if result["cuff"]:
        from datetime import datetime
        import pressure
        at = round(datetime.fromisoformat(result["cuff"]["at"]).timestamp() * 1000)
        try:
            link = pressure.linked_ecg(home, at)
            if link:
                result["ecg"] = link
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            result["ecg_error"] = True
    return json.dumps(result, allow_nan=False)


def ring_day(start, end):
    from bodyreadout import ring
    # Each block is published atomically. A day read need not block the Bluetooth writer.
    return json.dumps(ring.phone_hours(home, int(start), int(end)))


def review_ring(stamp, offset):
    from bodyreadout import ring_review
    result = ring_review.review(home, stamp, int(offset))
    return json.dumps(dict(text=ring_review.text(result), next_offset=result["next_offset"]))


def recent_ring():
    """Read a bounded history directly from validated originals, including nights without a watch."""
    from bodyreadout import ring
    rows = []
    with lock:
        paths = sorted((home / "ring").glob("*.bin"), reverse=True)[:7]
    for path in paths:
        try:
            if path.is_symlink() or path.stat().st_size > 1024 * 1024:
                continue
            samples = ring.parse(path.read_bytes(), path.name)["rows"]
        except (ValueError, OSError):
            continue
        rows.append(dict(stamp=path.stem, seconds=len(samples), **ring.sample_summary(samples)))
    return json.dumps(rows)


def preferences():
    from bodyreadout import config
    current = config.load()
    return json.dumps(dict(units=current.units, avoid=current.avoid))


def set_preferences(units, exclusions):
    import phone_archive
    import tempfile
    import tomllib
    from pulse_insights.platform_io import sync_dir
    with lock:
        if viewer:
            raise ValueError("Close workout views before changing preferences")
        path = db.parent/"config.toml"
        previous = tomllib.loads(phone_archive.settings(path.read_bytes() if path.exists() else b"").decode())
        avoid = json.loads(exclusions)
        if not isinstance(avoid,list):
            raise ValueError
        text = f"units = {json.dumps(units)}\navoid = {json.dumps(avoid)}\n"
        if "weight_lb" in previous:
            text += f"weight_lb = {previous['weight_lb']}\n"
        payload = phone_archive.settings(text.encode())
        with tempfile.NamedTemporaryFile(dir=db.parent,delete=False) as out:
            try:
                out.write(payload)
                out.flush()
                os.fsync(out.fileno())
                out.close()
                os.replace(out.name,path)
                sync_dir(db.parent)
            finally:
                Path(out.name).unlink(missing_ok=True)


def storage_status():
    import shutil
    import replay
    with lock:
        replay.clean(home)
        return shutil.disk_usage(root).free // (1024*1024)


screen = None


def screen_check(address):
    import display_link
    global screen
    if viewer:
        raise ValueError("Close the current view first")
    screen = display_link.Screen(address)
    return screen.fingerprint


def screen_pair(code):
    import secrets
    from bodyreadout import web, config
    global viewer
    with lock:
        if viewer or not screen:
            raise ValueError
        screen.connect(code)
        prefix = "/" + secrets.token_urlsafe(32) + "/"
        server = web.make_server(db, config.load(), 0, phone_prefix=prefix, display_only=True, screen=screen)
        url = f"http://127.0.0.1:{server.server_port}{prefix}tv"
        threading.Thread(target=server.serve_forever,daemon=True).start()
        viewer = server,url
        return url


def screen_close():
    global screen
    if screen is not None:
        paired = screen.token is not None
        screen.token = None
        screen = None
        if paired and viewer and viewer[1].endswith("/tv"):
            close_dashboard()


def desktop(action, *args):
    import desktop_link as link
    if action == "status":
        return link.status()
    if action == "pair":
        return link.pair(*args)
    if action == "resume":
        return link.resume()
    if action == "code":
        return link.marker().read_text()
    if action == "disconnect":
        return link.disconnect()
    if action == "import":
        return link.migrate(args[0], args[1].update if len(args) > 1 else None)
    return link.run(action, *args)


def ask_explanation(question, result, unit, raw, state):
    from bodyreadout import ask_explain
    # Pure computations on this turn's snapshot. Never re-open a source or execute model text.
    value = (ask_explain.step(raw, json.loads(state)) if state else
             ask_explain.begin(question, json.loads(result), unit))
    return json.dumps(value, allow_nan=False)


def ask_step(question, previous, raw, state, unit):
    import ask_agent
    with lock:
        return json.dumps(ask_agent.turn(question, previous, raw, json.loads(state), unit), allow_nan=False)


def cuff_command(action, session):
    import re, hmac
    if action not in ("prepare", "finish", "cancel") or not re.fullmatch("[a-f0-9]{32}", session):
        raise ValueError("Invalid request")
    with lock:
        key = home / "watch.token"
        if (root.parent/"return-paused").exists() or not key.is_file() or key.is_symlink():
            return ""
        token = key.read_text().strip()
        if not re.fullmatch("[a-f0-9]{64}", token):
            return ""
        body = f"investigate-v1/{action}/{session}/{time.time_ns()//1000000}"
        return f"workoutpulse://{body}/" + hmac.digest(token.encode(),body.encode(),"sha256").hex()


def cuff_bounds(session, start, end, elapsed_start, elapsed_end):
    import re
    from reading_store import store_reading
    a,b,m,n = map(int,(start,end,elapsed_start,elapsed_end))
    if (not re.fullmatch("[a-f0-9]{32}", session) or not 0 < b-a <= 180000
            or not 0 <= m < n or abs((b-a)-(n-m)) >= 500):
        raise ValueError("Invalid cuff timing")
    with lock:
        if (root.parent/"return-paused").exists():
            raise ValueError("History paused")
        store_reading(home/"pressure"/"bounds", dict(at=a,end=b,session=session,elapsed_start=m,elapsed_end=n))


def cuff_review(offset):
    from bodyreadout import cuff
    return json.dumps(cuff.investigate(int(offset), ring_access=True, ecg_access=True,
                                       imported=True),allow_nan=False)


def cuff_import(fd):
    from bodyreadout import cuff_csv
    with os.fdopen(os.dup(int(fd)), "rb") as stream:
        return str(cuff_csv.ingest(home, stream, paused=lambda: (root.parent/"return-paused").exists()))
