"""Opt-in release notifications. No device or workout data enters the request."""
import http.client
import json
import re
import threading
import time

from . import __version__, config

REPOSITORY = "davo20019/bodyreadout"
RELEASES = f"https://github.com/{REPOSITORY}/releases"
INTERVAL = 86400


def check():
    connection = http.client.HTTPSConnection('api.github.com', timeout=5)
    try:
        connection.request('GET', f'/repos/{REPOSITORY}/releases/latest',
                           headers={'User-Agent':'BodyReadout', 'Accept':'application/vnd.github+json'})
        response = connection.getresponse()
        if response.status == 404:
            return 'No public release found.'
        if response.status != 200:
            raise ValueError('Release service unavailable')
        doc = json.loads(response.read(262144))
        tag = doc.get('tag_name')
        if (doc.get('draft') or doc.get('prerelease') or not isinstance(tag,str)
                or not re.fullmatch(r'v[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}',tag)):
            raise ValueError('Unknown release format')
        if tuple(map(int,tag[1:].split('.'))) > tuple(map(int,__version__.split('.'))):
            return f'BodyReadout {tag} available. {RELEASES}/tag/{tag}'
        return f'BodyReadout {__version__} is current.'
    except (OSError,http.client.HTTPException,ValueError,AttributeError):
        return 'Unable to check for updates.'
    finally:
        connection.close()


def command(mode):
    flag = config.data_dir()/'update-checks'
    if mode == 'off':
        flag.unlink(missing_ok=True)
        return 'Automatic release checks disabled.'
    if mode == 'on':
        flag.touch()
        return 'Automatic release checks enabled. '+check()
    return check()


def automatic(notify):
    flag = config.data_dir()/'update-checks'
    def run():
        while flag.is_file():
            try:
                if time.time()-flag.stat().st_mtime >= INTERVAL:
                    # No creation if the user has disabled checks.
                    import os
                    os.utime(flag)
                    result = check()
                    if ' available.' in result and flag.exists():
                        notify(result)
            except OSError:
                return
            time.sleep(3600)
    if flag.is_file():
        threading.Thread(target=run,daemon=True).start()
