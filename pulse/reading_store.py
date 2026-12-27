"""Atomic owner-only files shared by the cuff and glucose receiver."""
from pulse_insights.platform_io import sync_dir
import json
import os
import tempfile
import threading
import time
from pathlib import Path


_lock = threading.Lock()


def store_reading(folder, record, *, allow_mark=False):
    at = record['at']
    folder.mkdir(exist_ok=True, mode=0o700)
    if folder.is_symlink():
        raise ValueError
    target = folder / f'{at}.json'
    # save() is called concurrently via asyncio.to_thread. Never overwrite a
    # different result at the same second or ACK a partial / conflicting record.
    with _lock:
        if target.is_symlink():
            raise ValueError
        publish = not target.exists()
        if not publish:
            existing = json.loads(target.read_bytes())
            if existing != record:
                # Only add a missing mark to the same meter test. A delayed retry
                # of the original unmarked test must never clear an answer.
                if not allow_mark or not isinstance(existing, dict) or dict(existing, when=None) != dict(record, when=None) or 'when' not in existing:
                    raise ValueError
                if existing['when'] is None:
                    publish = True
                elif record['when'] is not None:
                    raise ValueError
        if publish:
            with tempfile.NamedTemporaryFile(dir=folder, suffix='.tmp', delete=False) as f:
                tmp = Path(f.name)
                try:
                    f.write(json.dumps(record, separators=(',', ':'), allow_nan=False).encode())
                    f.flush()
                    os.fsync(f.fileno())
                    f.close()
                    os.replace(tmp, target)
                finally:
                    tmp.unlink(missing_ok=True)
        sync_dir(folder)


def newest(folder, fields):
    """The latest saved record's time and named fields, or None. Skip a wrong future clock."""
    if folder.is_symlink() or not folder.is_dir():
        return None
    limit = time.time_ns() // 1000000 + 120000
    times = (int(p.stem) for p in folder.glob('*.json') if p.stem.isascii() and p.stem.isdigit())
    for at in sorted((t for t in times if t <= limit), reverse=True):
        path = folder / f'{at}.json'
        try:
            if path.is_symlink():
                continue
            record = json.loads(path.read_bytes())
            if record['at'] == at:
                return {k: record[k] for k in ('at', *fields)}
        except (OSError, ValueError, KeyError, TypeError):
            continue
    return None


def latest(root):
    """What the phone's Today screen shows. Only the newest of each kind leaves the Mac."""
    return dict(glucose=newest(root / 'glucose', ('mg_dl',)),
                pressure=newest(root / 'pressure', ('systolic', 'diastolic')),
                weight=newest(root / 'weight', ('kg',)))
