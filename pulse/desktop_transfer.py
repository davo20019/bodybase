"""Private pipe between the native transfer window and the existing migration service."""

import base64
import json
import os
import select
import sys
import time

import phone_link as transfer
from pulse_insights.platform_io import data_path, lock


def send(stage, **details):
    print(json.dumps(dict(stage=stage, **details)), flush=True)


def read():
    line = sys.stdin.readline()
    if not line:
        raise EOFError
    return json.loads(line)


def guide(link, ip, cert):
    image = base64.b64encode(transfer.invitation_image(ip, cert)).decode("ascii")
    folder = link.folder
    previous = None
    while True:
        if (folder / "adopted").is_file():
            stage = "verify"
        elif (folder / "peer").is_file():
            stage = "import"
        else:
            stage = "scan"
        if stage == "scan" and previous in ("scan", "expired") and time.monotonic() >= link.expiry:
            stage = "expired"
        if stage != previous:
            if stage == "scan":
                with link.mutex:
                    if (folder / "peer").exists():
                        continue
                    code = link.invite()
                send(stage, image=image, code=code)
            else:
                send(stage)
            previous = stage
        if not select.select([sys.stdin], [], [], 0.4)[0]:
            continue
        action = read().get("action")
        if stage in ("scan", "expired") and action == "renew":
            previous = None
        if stage == "verify" and action == "finish":
            transfer.finish_transfer(link)
            send("done")
            return


def main():
    os.umask(0o077)
    tracker, health = data_path("tracker"), data_path("pulse")
    folder = tracker / "phone-link"
    ip = transfer.migration_address(folder, tracker, health)
    resume = folder.exists()
    send("resume" if resume else "ready")
    request = read()
    if request.get("action") != "prepare":
        return
    password = None if resume else request["password"]
    if not resume and len(password) < 12:
        raise SystemExit("Choose a passphrase with at least 12 characters.")
    with (
        (tracker / ".phone-link.lock").open("a+b") as guard,
        (tracker / "tracker.lock").open("a+b") as desktop,
    ):
        try:
            lock(guard, wait=False)
        except BlockingIOError:
            raise SystemExit("Another transfer is open. Close it before trying again.")
        if resume != folder.exists() or transfer.migration_address(folder, tracker, health) != ip:
            raise SystemExit("The Mac setup changed. Close this window and try again.")

        def retry(message):
            send(
                "retry",
                message=message.replace("press Return", "click Retry").replace("Press Return", "Click Retry"),
            )
            if read().get("action") != "retry":
                raise EOFError
            send("preparing")

        send("preparing")
        transfer.run_transfer(
            folder,
            tracker,
            health,
            desktop,
            ip,
            password,
            guide,
            retry=retry,
            progress=lambda _: send("preparing"),
        )


if __name__ == "__main__":
    try:
        main()
    except (EOFError, BrokenPipeError):
        pass
    except SystemExit as error:
        send("error", message=str(error))
    except Exception:
        send(
            "error",
            message="Transfer stopped. Check free space and Wi-Fi, then reopen Move history to phone. Keep your original files.",
        )
