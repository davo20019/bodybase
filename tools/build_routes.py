"""Makes the files in src/workout_tracker/routes from OpenStreetMap and open elevation data.

Only needed to add or change a route: pip install pillow, then run this.
"""
import heapq
import io
import json
import math
import statistics
import sys
import time
import urllib.parse
import urllib.request
from collections import defaultdict
from pathlib import Path

from PIL import Image

OUT = Path(__file__).parent.parent / "src/workout_tracker/routes"
STEP, ZOOM = 25, 14  # metres between points; about 7 m per elevation pixel here
ROUTES = [  # start and end as longitude, latitude; the same place twice makes a loop
    dict(id="acadia", name="Acadia: Park Loop Road", kind="bike", road="^Park Loop Road",
         box=(44.28, -68.30, 44.42, -68.14), start=(-68.1838, 44.3297), end=(-68.1838, 44.3297)),
    dict(id="blue-ridge", name="Blue Ridge Parkway: Asheville to Craggy Gardens", kind="bike", road="^Blue Ridge Parkway$",
         box=(35.62, -82.50, 35.78, -82.24), start=(-82.4834, 35.5940), end=(-82.3796, 35.6993)),
    dict(id="grand-canyon", name="Grand Canyon: Rim Trail", kind="treadmill", road="Rim Trail",
         box=(36.03, -112.24, 36.09, -112.06), start=(-112.1071, 36.0608), end=(-112.1669, 36.0690), bridge=400),
]


def distance(a, b):
    x = math.radians(b[0] - a[0]) * math.cos(math.radians((a[1] + b[1]) / 2))
    return 6371000 * math.hypot(x, math.radians(b[1] - a[1]))


def fetch(url, data=None):
    for wait in (5, 20, 60):
        try:
            request = urllib.request.Request(url, data, {"User-Agent": "workout-tracker route builder"})
            return urllib.request.urlopen(request, timeout=120).read()
        except OSError as e:
            print("  retrying:", e)
            time.sleep(wait)
    raise SystemExit(f"could not fetch {url}")


def ways(r):
    query = f'[out:json][timeout:90];way["highway"]["name"~"{r["road"]}"]{r["box"]};out geom;'
    return json.loads(fetch("https://overpass-api.de/api/interpreter",
                            urllib.parse.urlencode({"data": query}).encode()))["elements"]


def shortest(edges, start, end):
    """Dijkstra. With start == end it finds the way around, not a zero-length path."""
    queue = [(length, other, start) for other, length in edges[start].items()]
    heapq.heapify(queue)
    back = {}
    while queue:
        d, node, previous = heapq.heappop(queue)
        if node in back:
            continue
        # Turning straight back isn't a loop.
        if node == end == start and previous in edges[start]:
            continue
        back[node] = previous
        if node == end:
            path = [node, previous]
            while path[-1] != start:
                path.append(back[path[-1]])
            return path[::-1]
        for other, length in edges[node].items():
            heapq.heappush(queue, (d + length, other, node))
    raise SystemExit("no way through")


def trace(r):
    edges = defaultdict(dict)
    for w in ways(r):
        line = [(p["lon"], p["lat"]) for p in w["geometry"]]
        for a, b in zip(line, line[1:]):
            edges[a][b] = distance(a, b)
            if w["tags"].get("oneway") != "yes":
                edges[b][a] = distance(a, b)
            else:
                edges[b]  # so every point exists
    if bridge := r.get("bridge"):  # short stretches mapped under another name
        points = list(edges)
        for a in points:
            for b in points:
                if a != b and b not in edges[a] and (d := distance(a, b)) < bridge:
                    edges[a][b] = d * 4  # only when there is no mapped way
    near = lambda p: min(edges, key=lambda n: distance(n, p))
    a, b = near(r["start"]), near(r["end"])
    path = shortest(edges, a, b)
    print("  longest straight jump:", round(max(distance(p, q) for p, q in zip(path, path[1:]))), "m")
    return path


def evenly(path):
    out, left = [path[0]], STEP
    for a, b in zip(path, path[1:]):
        d = distance(a, b)
        at = left
        while at <= d:
            out.append((a[0] + (b[0] - a[0]) * at / d, a[1] + (b[1] - a[1]) * at / d))
            at += STEP
        left = at - d
    return out


tiles = {}


def height(lon, lat):
    n = 2 ** ZOOM
    x = (lon + 180) / 360 * n
    y = (1 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2 * n
    key = int(x), int(y)
    if key not in tiles:
        url = f"https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{ZOOM}/{key[0]}/{key[1]}.png"
        tiles[key] = Image.open(io.BytesIO(fetch(url))).convert("RGB")
    r, g, b = tiles[key].getpixel((int(x % 1 * 256), int(y % 1 * 256)))
    return r * 256 + g + b / 256 - 32768


def smooth(h):
    """Roads are graded, bridged and tunnelled; the ground under them isn't."""
    window = lambda v, k, f: [f(v[max(0, i - k):i + k + 1]) for i in range(len(v))]
    return window(window(h, 10, statistics.median), 8, statistics.fmean)


for r in ROUTES:
    if len(sys.argv) > 1 and r["id"] not in sys.argv[1:]:
        continue
    print(r["id"])
    points = evenly(trace(r))
    heights = smooth([height(*p) for p in points])
    grades = [(b - a) / STEP * 100 for a, b in zip(heights, heights[1:])]
    climb = sum(max(0, b - a) for a, b in zip(heights, heights[1:]))
    print(f"  {len(points) * STEP / 1609.344:.1f} mi, climb {climb * 3.28084:.0f} ft, "
          f"{min(heights) * 3.28:.0f}-{max(heights) * 3.28:.0f} ft, grade {min(grades):.1f} to {max(grades):.1f}%")
    (OUT / f"{r['id']}.json").write_text(json.dumps({
        "id": r["id"], "name": r["name"], "kind": r["kind"], "step_m": STEP, "loop": r["start"] == r["end"],
        "climb_m": round(climb), "credit": "Route © OpenStreetMap contributors (ODbL)",
        "points": [[round(x, 6), round(y, 6), round(z, 1)] for (x, y), z in zip(points, heights)]},
        separators=(",", ":")) + "\n")
    time.sleep(3)
