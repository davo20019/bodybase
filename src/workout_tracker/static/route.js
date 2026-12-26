// Follows a real route from above and behind, using free map data.
const Route = (() => {
  let route = null, map = null, ready = false, wanted = null, status = "none", last = null, me = null;
  const TILES = "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer/tile/{z}/{y}/{x}";
  const HEIGHTS = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png";

  const at = m => {
    const f = Math.max(0, Math.min(route.points.length - 1.001, m / route.step_m)), i = Math.floor(f), t = f - i;
    return route.points[i].map((v, k) => v + (route.points[i + 1][k] - v) * t);
  };
  const heading = (a, b) => {
    const x = (b[0] - a[0]) * Math.cos(a[1] * Math.PI / 180), y = b[1] - a[1];
    return Math.atan2(x, y) * 180 / Math.PI;
  };
  const script = src => new Promise((ok, no) => {
    const s = document.createElement("script"); s.src = src; s.onload = ok; s.onerror = no; document.head.append(s);
  });

  function camera(m) {
    const here = at(m), ahead = at(m + 120);
    return { center: [ahead[0], ahead[1]], bearing: heading(at(Math.max(0, m - 100)), at(m + 600)), here };
  }

  async function open(id, el) {
    route = map = null; ready = false; last = null; status = "loading"; el.replaceChildren();
    const got = await (await fetch(`/routes/${id}`)).json();
    if (wanted !== id) return;
    route = got;
    if (!document.createElement("canvas").getContext("webgl2")) { status = "no-webgl"; return; }
    try {
      if (!window.maplibregl) await script("/maplibre-gl.js");
      const start = camera(0), line = { type: "Feature", geometry: { type: "LineString", coordinates: route.points.map(p => [p[0], p[1]]) } };
      map = new maplibregl.Map({
        container: el, interactive: false, attributionControl: false, pixelRatio: 1, fadeDuration: 0, maxPitch: 80,
        center: start.center, bearing: start.bearing, zoom: 14.9, pitch: 69,
        style: { version: 8,
          sources: {
            photo: { type: "raster", tiles: [TILES], tileSize: 256, maxzoom: 16 },
            height: { type: "raster-dem", tiles: [HEIGHTS], tileSize: 256, maxzoom: 14, encoding: "terrarium" },
            route: { type: "geojson", data: line } },
          terrain: { source: "height", exaggeration: 1.2 },
          sky: { "sky-color": "#6fa3cc", "horizon-color": "#dbe8ef", "fog-color": "#dbe8ef", "sky-horizon-blend": .6, "horizon-fog-blend": .6, "fog-ground-blend": .7 },
          layers: [
            { id: "photo", type: "raster", source: "photo" },
            { id: "route", type: "line", source: "route", layout: { "line-cap": "round", "line-join": "round" }, paint: { "line-color": "#f0a63c", "line-width": 7 } }] },
      });
      const dot = document.createElement("div");
      dot.className = "me";
      me = new maplibregl.Marker({ element: dot, opacityWhenCovered: "1" }).setLngLat(start.here.slice(0, 2)).addTo(map);
      map.on("style.load", () => { ready = true; });
      map.on("load", () => { status = "ok"; });
      map.on("error", () => { if (status === "loading") status = "tile-error"; });
    } catch { status = "failed"; }
  }

  return {
    get status() { return status; },
    get route() { return route; },
    show(r, el) {
      if (wanted !== r.id) { wanted = r.id; open(r.id, el).catch(() => { wanted = null; status = "failed"; }); return; }
      if (!ready) return;
      const c = camera(r.position_m), jump = last === null || Math.abs(r.position_m - last) > 60;
      last = r.position_m;
      me.setLngLat(c.here.slice(0, 2));
      const turn = ((c.bearing - map.getBearing() + 540) % 360) - 180, view = { center: c.center, bearing: map.getBearing() + (jump ? turn : turn * .35) };
      jump ? map.jumpTo(view) : map.easeTo({ ...view, duration: 1100, easing: t => t });
    },
  };
})();
