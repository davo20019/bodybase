"""Forward a paired phone's device requests to this computer's tracker only."""
import http.client
import json
import tomllib

from pulse_insights.platform_io import data_path

ACTIONS = {"state", "scan", "inspect", "connect", "rename", "forget", "enable", "phone"}
OFFLINE = {"error": "Open the updated BodyReadout tracker on your Mac and try again."}


def request(doc):
    if (set(doc) != {"devices", "body"} or not isinstance(doc["devices"], str)
            or doc["devices"] not in ACTIONS or not isinstance(doc["body"], dict)):
        return {"error": "Unknown device request."}
    body = json.dumps(doc["body"]).encode()
    if len(body) > 2048:
        return {"error": "Device request too large."}
    try:
        path = data_path("tracker") / "config.toml"
        port = tomllib.loads(path.read_text(encoding="utf-8")).get("web_port", 8770) if path.is_file() else 8770
        if type(port) is not int or not 0 < port <= 65535:
            return OFFLINE
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=28)
        try:
            conn.request("POST", "/devices/" + doc["devices"], body,
                         {"X-Workout": "1", "Content-Type": "application/json"})
            res = conn.getresponse()
            raw = res.read(262145)
            if res.status == 409 and len(raw) < 512:
                return {"error": raw.decode()}
            if res.status == 200 and len(raw) <= 262144:
                result = json.loads(raw)
                if isinstance(result, dict):
                    return result
        finally:
            conn.close()
    except (ValueError, OSError, http.client.HTTPException):
        pass
    return OFFLINE
