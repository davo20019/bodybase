"""Host-specific storage for the tracker, receivers, browser UI and MCP."""
from contextlib import contextmanager
import os
from pathlib import Path
import sys


def data_path(component):
    name = {'pulse': 'BodyReadout Health', 'tracker': 'BodyReadout'}[component]
    override = os.environ.get('BODYREADOUT_HEALTH_HOME' if component == 'pulse' else 'BODYREADOUT_HOME')
    if override:
        return Path(override).expanduser()
    if sys.platform == 'darwin':
        return Path.home() / 'Library/Application Support' / name
    if sys.platform == 'win32':
        return Path(os.environ.get('LOCALAPPDATA') or Path.home()/'AppData/Local') / 'BodyReadout' / name
    root = os.environ.get('XDG_DATA_HOME')
    return (Path(root) if root and Path(root).is_absolute() else Path.home()/'.local/share') / name.lower().replace(' ', '-')


def private_dir(path):
    # Python 3.13+ creates the Windows directory with a user/admin-only ACL.
    if os.name == 'nt' and sys.version_info < (3, 13):
        raise RuntimeError('Use Python 3.13 or later for private storage on Windows')
    if is_link(path):
        raise ValueError('Use a private data folder, not a link')
    path.mkdir(parents=True, exist_ok=True, mode=0o700)
    return path


def is_link(path):
    return path.is_symlink() or getattr(path, 'is_junction', lambda: False)()


def sync_dir(path):
    # Windows cannot fsync a directory via os.open. Writers flush the file
    # before the same-directory atomic rename on every platform.
    if os.name == 'nt':
        return
    fd = os.open(path, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def lock(file, *, wait=True):
    """Hold until the handle closes. Lock the same byte in every process."""
    if os.name == 'nt':
        import msvcrt
        file.seek(0)
        try:
            msvcrt.locking(file.fileno(), msvcrt.LK_LOCK if wait else msvcrt.LK_NBLCK, 1)
        except OSError as exc:
            raise BlockingIOError('Lock unavailable') from exc
    else:
        import fcntl
        fcntl.flock(file, fcntl.LOCK_EX | (0 if wait else fcntl.LOCK_NB))


@contextmanager
def lock_directory(path):
    if is_link(path):
        raise ValueError('Linked directory')
    if os.name == 'nt':
        marker = path/'.bodyreadout.lock'
        if is_link(marker):
            raise ValueError('Linked lock')
        with marker.open('a+b') as handle:
            lock(handle)
            yield
    else:
        import fcntl
        fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX)
            yield
        finally:
            os.close(fd)


def open_photo(path):
    return open_binary(path)


def open_binary(path, *, buffering=-1):
    """Read a local file without following a substituted link on any host."""
    if is_link(path):
        raise ValueError('Linked file')
    if os.name == 'nt':
        # Verify the handle still refers to the regular file we checked.
        before = path.lstat()
        handle = path.open('rb', buffering=buffering)
        if not os.path.samestat(before, os.fstat(handle.fileno())):
            handle.close()
            raise ValueError('File changed')
        return handle
    return os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW), 'rb', buffering=buffering)


def private_file(path):
    if is_link(path) or not path.is_file():
        return False
    if os.name != 'nt':
        return not path.stat().st_mode & 0o077
    # Windows st_mode does not represent permissions. Reject broader grants.
    import win32api
    import win32security as sec
    import win32con
    token = sec.OpenProcessToken(win32api.GetCurrentProcess(), win32con.TOKEN_QUERY)
    allowed = {sec.ConvertSidToStringSid(sec.GetTokenInformation(token, sec.TokenUser)[0]),
               'S-1-5-18', 'S-1-5-32-544'}  # SYSTEM, Administrators
    info = sec.GetFileSecurity(str(path), sec.DACL_SECURITY_INFORMATION | sec.OWNER_SECURITY_INFORMATION)
    acl = info.GetSecurityDescriptorDacl()
    if acl is None or sec.ConvertSidToStringSid(info.GetSecurityDescriptorOwner()) not in allowed:
        return False
    # Python's private folders grant access to OWNER RIGHTS, meaning the owner checked above.
    allowed.add('S-1-3-4')
    for i in range(acl.GetAceCount()):
        header, _, sid = acl.GetAce(i)
        if header[0] != sec.ACCESS_DENIED_ACE_TYPE and sec.ConvertSidToStringSid(sid) not in allowed:
            return False
    return True


def publish_new(temporary, target):
    """Publish a flushed sibling exactly once. Android app storage forbids hard links."""
    if not hasattr(sys, "getandroidapilevel"):
        os.link(temporary, target)
        return
    with lock_directory(target.parent):
        if is_link(target) or target.exists():
            raise FileExistsError
        os.rename(temporary, target)
