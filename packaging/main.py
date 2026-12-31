"""One installed Mac bundle. Workers bypass tracking, the menu bar and logging."""
import locale
import os
from pathlib import Path
import runpy
import sys

sys.dont_write_bytecode = True
# The Mac launcher starts in the C locale. Reports and client settings use UTF-8.
locale.setlocale(locale.LC_CTYPE, "UTF-8")
for stream in (sys.stdin, sys.stdout):
    if stream is not None:
        stream.reconfigure(encoding="utf-8")
resources = Path(os.environ["RESOURCEPATH"])
binary = resources.parent / "MacOS/BodyReadout"
mode = sys.argv[1] if len(sys.argv) > 1 else ""
if mode in ("--phone-mcp", "--assistant-setup"):
    import phone_assistants
    phone_assistants.main(str(binary))
elif mode in ("--desktop", "--transfer-worker", "--check-workers"):
    sys.path.insert(0, str(resources / "pulse"))
    if mode == "--check-workers":
        import desktop_transfer
        import review
        assert desktop_transfer.transfer.invitation_image("10.0.0.2", "test").startswith(b"\x89PNG")
        print("Dashboard and transfer modules verified")
    else:
        runpy.run_module("review" if mode == "--desktop" else "desktop_transfer", run_name="__main__")
elif mode == "--check":
    from bodyreadout.app import phone_companion
    phone_companion()
else:
    from bodyreadout.app import main
    main()
