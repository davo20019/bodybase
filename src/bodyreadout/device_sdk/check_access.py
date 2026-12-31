"""Exercise phone MCP discovery in an isolated process without invoking any sensor reader."""
import json
from pathlib import Path
import sys


def check():
    repo = Path(__file__).resolve().parents[3]
    sys.path[:0] = [str(repo / path) for path in ("src", "pulse/night-phone/app/src/main/python", "pulse")]
    import local_mcp as mcp

    scopes = {}
    for permission, readers in mcp.DEVICE_GROUPS.items():
        allowed = mcp.Grant([permission])
        pinned = mcp.Grant([permission], {"tools": [], "resources": []})
        denied = mcp.Grant([])
        for reader in readers:
            tool = mcp.schema(reader)
            name = tool["name"]
            if (not tool["annotations"]["readOnlyHint"] or allowed.tools.get(name) is not reader
                    or name in pinned.tools or name in denied.tools):
                raise ValueError(f"Unexpected MCP access for {name}")
            scopes[tool["_meta"]["bodyreadout/measurement"]] = permission
    return scopes


if __name__ == "__main__":
    print(json.dumps(check()))
