// The person on the workout screen: pedals at your cadence, or walks at your speed, and stops when you do.
// Also beats the heart beside your heart rate. Uses joint() from figure.js.
const Mover = (() => {
  const want = { kind: null, turns: 0, bpm: 0 };
  let turn = 0, pace = 0, beat = 0, before = 0, parts = null, svg = null;
  const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
  const xy = p => p.map(n => n.toFixed(1)).join();

  function add(tag, cls, attrs = {}) {
    const e = document.createElementNS("http://www.w3.org/2000/svg", tag);
    e.setAttribute("class", cls);
    for (const k in attrs) e.setAttribute(k, attrs[k]);
    return svg.appendChild(e);
  }

  function build(kind) {
    svg.replaceChildren();
    parts = { kind };
    parts.farLeg = add("path", "limb far");
    parts.farArm = add("path", "limb far arm");
    if (kind === "bike") {
      add("path", "machine", { d: "M52,184H176M98,150L78,94M66,92H90M98,150L144,184M98,150L74,184M144,150L138,76M130,76H150" });
      add("circle", "machine", { cx: 146, cy: 150, r: 25 });
      parts.crank = add("path", "machine thin");
      parts.spoke = add("path", "machine thin");
    } else {
      add("path", "machine", { d: "M34,184H172M160,184L170,84M150,84H176" });
    }
    parts.body = add("path", "limb torso");
    parts.leg = add("path", "limb");
    parts.arm = add("path", "limb arm");
    parts.head = add("circle", "head", { r: 12 });
  }

  function limb(el, from, to, length, side) {
    el.setAttribute("d", `M${xy(from)}L${xy(joint(...from, ...to, length, side))}L${xy(to)}`);
  }

  function bike(a) {
    const hip = [80, 88], shoulder = [108, 46], hand = [138, 74], middle = [98, 150];
    const foot = t => [middle[0] + 14 * Math.cos(t), middle[1] + 14 * Math.sin(t)];
    limb(parts.leg, hip, foot(a), 41, 1);
    limb(parts.farLeg, hip, foot(a + Math.PI), 41, 1);
    limb(parts.arm, shoulder, hand, 23, -1);
    parts.body.setAttribute("d", `M${xy(hip)}L${xy(shoulder)}`);
    parts.head.setAttribute("cx", 121); parts.head.setAttribute("cy", 26);
    parts.crank.setAttribute("d", `M${xy(foot(a))}L${xy(foot(a + Math.PI))}`);
    const s = t => [146 + 25 * Math.cos(t), 150 + 25 * Math.sin(t)];
    parts.spoke.setAttribute("d", `M${xy(s(a * 2))}L${xy(s(a * 2 + Math.PI))}`);
  }

  function walk(a) {
    const rise = 1.5 * Math.cos(2 * a), hip = [98, 104 + rise], shoulder = [102, 56 + rise];
    // Each foot rides back on the belt for half a turn, then swings forward through the air.
    const foot = t => { const c = Math.cos(t), s = Math.sin(t); return [98 + 24 * c, 180 - (s < 0 ? -s * 11 : 0)]; };
    const hand = t => [106 - 17 * Math.cos(t), 98 + rise - 4 * Math.abs(Math.cos(t))];
    limb(parts.leg, hip, foot(a), 41, 1);
    limb(parts.farLeg, hip, foot(a + Math.PI), 41, 1);
    limb(parts.arm, shoulder, hand(a), 23, -1);
    limb(parts.farArm, shoulder, hand(a + Math.PI), 23, -1);
    parts.body.setAttribute("d", `M${xy(hip)}L${xy(shoulder)}`);
    parts.head.setAttribute("cx", 106); parts.head.setAttribute("cy", 32 + rise);
  }

  function frame(now) {
    const dt = Math.min((now - before) / 1000, .1);
    before = now;
    if (want.kind) {
      pace += (want.turns - pace) * Math.min(1, dt * 2.5);  // speeds up and slows down smoothly
      if (pace < .02 && !want.turns) pace = 0;
      turn = (turn + pace * dt) % 1;
      beat = (beat + want.bpm / 60 * dt) % 1;
      if (parts.kind !== want.kind) build(want.kind);
      (want.kind === "bike" ? bike : walk)((calm ? .1 : turn) * 2 * Math.PI);
      const heart = document.getElementById("heart");
      if (heart && !calm) heart.style.transform = `scale(${1 + .2 * Math.exp(-beat * 7) * Math.min(1, beat * 25)})`;
    }
    requestAnimationFrame(frame);
  }

  return {
    show(el, kind, now) {
      if (!svg) { svg = el; parts = {}; requestAnimationFrame(frame); }
      want.kind = kind;
      // One turn is two steps. Treadmills don't report steps, so the walking rhythm is a guess from the speed.
      want.turns = kind === "bike" ? (now.cadence_rpm || 0) / 60 : now.speed_kmh ? (70 + 8 * now.speed_kmh) / 120 : 0;
      want.bpm = now.heart_rate || 0;
    },
    hide() { want.kind = null; },
  };
})();
