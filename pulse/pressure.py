"""Private, idempotent receiver for the Pixel's A&D cuff."""
import time
from reading_store import store_reading

FIELDS = {'kind', 'at', 'systolic', 'diastolic', 'pulse', 'irregular', 'source'}


def store_pressure(root, record):
    if (type(record) is not dict or set(record) != FIELDS
            or record['kind'] != 'pressure-v1' or record['source'] != 'A&D UA-651BLE'):
        raise ValueError
    at, sys, dia, pulse = (record[k] for k in ('at', 'systolic', 'diastolic', 'pulse'))
    if (type(at) is not int or not 0 < at <= time.time_ns() // 1000000 + 120000
            or type(sys) is not int or type(dia) is not int or not 0 < dia < sys <= 65535
            or (pulse is not None and (type(pulse) is not int or not 0 < pulse <= 65535))
            or (record['irregular'] is not None and type(record['irregular']) is not bool)):
        raise ValueError
    store_reading(root / 'pressure', record)


def ecg_ticket(root, at, now, token):
    """Reserve one opaque watch session for this exact committed cuff record."""
    import hashlib
    import hmac
    import json
    import re
    import uuid
    if (type(at) is not int or (at != 0 and not -5000 <= now - at < 120000)
            or not re.fullmatch("[0-9a-f]{64}", token)):
        return ""
    if at == 0:
        body = f"cuff-v1/test/{uuid.uuid4().hex}/{now}"
        tag = hmac.new(token.encode("ascii"), body.encode("ascii"), hashlib.sha256).hexdigest()
        return f"workoutpulse://{body}/{tag}"
    folder = root / "pressure"
    path = folder / f"{at}.json"
    links = folder / "ecg"
    if folder.is_symlink() or path.is_symlink() or links.is_symlink():
        return ""
    reading = json.loads(path.read_bytes())
    if (reading.get("at") != at or reading.get("irregular") is not True
            or reading.get("kind") != "pressure-v1" or reading.get("source") != "A&D UA-651BLE"):
        return ""
    if (links / path.name).exists() or any(p.stem.isdecimal() and int(p.stem) > at
                                          for p in folder.glob("*.json")):
        return ""
    # Persist before dispatch. Retries and imports cannot re-alert or reassign the ECG.
    session = uuid.uuid4()
    store_reading(links, dict(at=at, session=str(session)))
    body = f"cuff-v1/ecg/{session.hex}/{now}"
    tag = hmac.new(token.encode("ascii"), body.encode("ascii"), hashlib.sha256).hexdigest()
    return f"workoutpulse://{body}/{tag}"


def linked_ecg(root, at):
    """Return a link only after the matching, complete ECG has arrived."""
    import json
    import uuid
    import archive
    links = root / "pressure" / "ecg"
    path = links / f"{at}.json"
    if links.is_symlink() or path.is_symlink() or not path.is_file():
        return None
    link = json.loads(path.read_bytes())
    sid = str(uuid.UUID(link["session"]))
    if link["at"] != at or link["session"] != sid:
        return None
    folder = root / "sessions" / sid
    target = folder / "0000000.gz"
    if folder.is_symlink() or target.is_symlink() or not target.is_file():
        return None
    import zlib
    try:
        meta, body = archive.decode(target.read_bytes())
    except zlib.error as error:
        raise ValueError("Invalid ECG archive") from error
    if (meta["session"] != sid or meta["mode"] != "research" or meta["part"] != 0
            or meta.get("final") is not True or len(meta["sensors"]) != 1
            or meta["sensors"][0].get("id") != 91002
            or meta["sensors"][0].get("type") != "samsung.sdk.ecg"
            or not body.strip().endswith(b" -2 0 1")):
        return None
    return dict(recording_id=sid, at=meta["epoch_ms"])


def save_context(home, reading, context):
    """A first-receipt sidecar. Never change the stored reading on retransmission."""
    import re
    required = {"received","features","status","intermediate","version","cuff","watch","ring"}
    if (not isinstance(context, dict) or set(context) not in (required, required | {"session","start"})
            or context["version"] != 1 or type(context["intermediate"]) is not bool
            or type(context["received"]) is not int or context["received"] < reading["at"]-120000
            or any(context[k] is not None and (type(context[k]) is not int or not 0 <= context[k] <= 65535)
                   for k in ("status","features"))
            or any(context[k] not in ("left","right","unknown") for k in ("cuff","watch","ring"))):
        raise ValueError("Invalid cuff context")
    if "session" in context and (not re.fullmatch("[a-f0-9]{32}",context["session"])
                                or type(context["start"]) is not int
                                or not -1000 <= reading["at"]-context["start"] <= 180000):
        raise ValueError("Invalid session")
    folder = home / "pressure" / "quality"
    target = folder / f"{reading['at']}.json"
    if not target.exists():
        store_reading(folder, dict(context, at=reading["at"]))
