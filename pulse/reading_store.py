"""Atomic owner-only files shared by the cuff and glucose receiver."""
import json
import os
import tempfile
import threading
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
        fd = os.open(folder, os.O_RDONLY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)
