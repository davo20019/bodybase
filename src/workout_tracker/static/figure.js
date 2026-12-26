// A simple figure that moves between the two ends of each exercise.
// Only neck, hip, foot and hand positions are given; knees and elbows are worked out.
const POSES = {
  goblet_squat: { a: [100,33, 100,65, 100,110, 111,44], b: [99,61, 83,88, 100,110, 111,72], knee: 1, elbow: -1 },
  row: { a: [102,54, 72,66, 72,110, 102,87], b: [102,54, 72,66, 72,110, 90,68], knee: 1, elbow: 1, bench: true },
  floor_press: { a: [80,103, 112,104, 142,110, 82,86], b: [80,103, 112,104, 142,110, 82,70], knee: 1, elbow: -1, ground: true },
  deadlift: { a: [100,33, 100,65, 100,110, 103,66], b: [116,53, 88,68, 100,110, 113,86], knee: 1, elbow: 1 },
  press: { a: [100,33, 100,65, 100,110, 110,29], b: [100,33, 100,65, 100,110, 102,0], knee: 1, elbow: -1 },
  plank: { a: [68,84, 99,92, 143,108, 86,110], b: [68,84, 99,92, 143,108, 86,110], knee: 1, elbow: 1, still: true, elbowAt: [68,110], empty: true },
  chair_squat: { a: [100,33, 100,65, 100,110, 129,43], b: [99,61, 83,88, 100,110, 129,69], knee: 1, elbow: 1, empty: true },
  split_squat: { a: [100,33, 100,67, 116,110, 103,65], b: [100,52, 100,86, 116,110, 103,84], knee: 1, elbow: 1, foot2: [80,110], empty: true },
  glute_bridge: { a: [66,106, 98,106, 122,110, 98,110], b: [66,106, 96,90, 122,110, 98,110], knee: 1, elbow: 1, elbowAt: [82,109], head: [53,106], ground: true, empty: true },
  calf_raise: { a: [100,33, 100,65, 100,110, 101,66], b: [103,25, 103,57, 103,102, 104,58], knee: 1, elbow: 1, toe: [109,110], empty: true },
  dead_bug: { a: [70,106, 102,106, 125,83, 72,73], b: [70,106, 102,106, 146,100, 44,88], knee: 1, elbow: 1, foot2: [125,83], hand2: [72,73], ground: true, empty: true },
};
const LEG = 23, ARM = 17;

function joint(x1, y1, x2, y2, len, side) {
  const dx = x2 - x1, dy = y2 - y1, d = Math.hypot(dx, dy) || 1, h = Math.sqrt(Math.max(0, len * len - d * d / 4));
  return [(x1 + x2) / 2 + side * h * dy / d, (y1 + y2) / 2 - side * h * dx / d];
}

function figure(svg, id) {
  const p = POSES[id];
  if (svg.dataset.id === id) return;
  svg.dataset.id = id;
  svg.setAttribute("viewBox", "40 -14 120 130");
  const still = p.still || matchMedia("(prefers-reduced-motion: reduce)").matches;
  const draw = now => {
    if (svg.dataset.id !== id || !svg.isConnected) return;
    const phase = still ? (p.still ? 0 : 1) : (1 - Math.cos(now / 1000 * 2 * Math.PI / 3.6)) / 2;
    const [nx, ny, hx, hy, fx, fy, ax, ay] = p.a.map((v, i) => v + (p.b[i] - v) * phase);
    const [kx, ky] = joint(hx, hy, fx, fy, LEG, p.knee), [ex, ey] = p.elbowAt || joint(nx, ny, ax, ay, ARM, p.elbow);
    const t = Math.hypot(nx - hx, ny - hy);
    const [headX, headY] = p.head || [nx + (nx - hx) / t * 12, ny + (ny - hy) / t * 12];
    const limb = (...q) => `<polyline points="${q.join(" ")}"/>`;
    svg.innerHTML = `<g fill="none" stroke="currentColor" stroke-width="7" stroke-linecap="round" stroke-linejoin="round">
      <path d="M40 114.5H160" stroke-width="1.5" opacity=".5"/>
      ${p.bench ? `<path d="M118 82H158M124 83V113M152 83V113" stroke-width="4" opacity=".5"/>${limb(nx, ny, 122, 79)}` : ""}
      ${limb(nx, ny, hx, hy)}${limb(hx, hy, kx, ky, fx, fy)}${p.toe ? limb(fx, fy, ...p.toe) : limb(fx, fy, fx + (p.ground || !p.still ? 6 : 0), fy)}${p.foot2 ? limb(hx, hy, ...joint(hx, hy, ...p.foot2, LEG, p.knee), ...p.foot2, p.foot2[0] + 6, p.foot2[1]) : ""}${p.hand2 ? limb(nx, ny, ...p.hand2) : ""}${limb(nx, ny, ex, ey, ax, ay)}</g>
      <circle cx="${headX}" cy="${headY}" r="8" fill="currentColor"/>
      ${p.empty ? "" : `<circle cx="${ax}" cy="${ay}" r="7.5" fill="var(--weight)"/>`}`;
    if (!still) requestAnimationFrame(draw);
  };
  draw(0);
}
