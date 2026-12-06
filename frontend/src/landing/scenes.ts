import { bayer, canopy, cloud, hash2, hex, noise, Raster, seeded, trunk } from "./pixel";

/**
 * Procedural scenes for the landing page. Each scene is a stack of layers
 * (back → front) so the hero can parallax on scroll. Text sits over the top of
 * the sky, which is kept dark enough for white text (≥ 4.5:1 down to band 4).
 */

export type LayerName = "sky" | "clouds" | "far" | "near" | "fg";
export const LAYERS: LayerName[] = ["sky", "clouds", "far", "near", "fg"];

export interface Rect {
  x: number;
  y: number;
  w: number;
  h: number;
}

export interface LaptopGeo {
  lid: Rect;
  screen: Rect;
  deck: Rect;
}

export interface Scene {
  layers: Partial<Record<LayerName, Raster>>;
  /** Laptop display, in logical pixels, for the animated waveform & audit overlay. */
  screen?: Rect;
  /** Full laptop geometry (lid, screen, deck) for stepped pixel-art motion overlays. */
  laptop?: LaptopGeo;
}

const SKY = ["#1559c0", "#1a60c6", "#1f67cc", "#246ed1", "#2a76d6", "#3a86de", "#4f98e6", "#68aaed", "#80b9f0"].map(hex);
/** Band boundaries in CSS px from the top of the scene (scaled up on mobile). */
const SKY_STOPS = [0, 90, 170, 240, 300, 355, 405, 450, 500];

const P = {
  cloud: ["#ffffff", "#e7f1fb", "#c9def4", "#a9c7ea"].map(hex),
  cityFar: hex("#a5c3e8"),
  cityNear: hex("#86acdc"),
  cityTower: hex("#7499cc"),
  window: hex("#cfe0f5"),
  hill: ["#86c95f", "#78bd55", "#6ab14d"].map(hex),
  grass: ["#3d8b34", "#4a9a39", "#58a93f", "#68b845", "#7dc84f", "#97d75d"].map(hex),
  shadow: hex("#2f6f2c"),
  leaf: ["#1f4f29", "#2a6430", "#367a37", "#46923e", "#5eab46", "#7cc552", "#9bd862"].map(hex),
  farLeaf: ["#4f9a53", "#5aa65a", "#67b161", "#79bf68"].map(hex),
  bark: ["#3f2b1c", "#553a25", "#6c4b2e", "#855d37"].map(hex),
  path: ["#a8834f", "#c19a62", "#d6b277"].map(hex),
  chassis: hex("#1d2431"),
  chassisMid: hex("#283244"),
  chassisEdge: hex("#3a4760"),
  hinge: hex("#131822"),
  key: hex("#4c5b77"),
  trackpad: hex("#1a2230"),
  screen: hex("#2b4f8c"),
  screenDark: hex("#1c3666"),
  screenHi: hex("#4a6fb0"),
  cam: hex("#80b9f0"),
  flower: ["#f6e7a1", "#ffffff", "#d9c9f5"].map(hex),
  stem: hex("#3b8834"),
  paper: hex("#f4f3ee"),
  skyBright: ["#2a76dc", "#3e8ce6", "#58a4ef", "#77bbf6", "#9ad0fa"].map(hex),
  petal: ["#e39d14", "#f5c224", "#ffdf59", "#fff09c"].map(hex),
  seed: ["#27190e", "#3f2b1c", "#5a3d28", "#785233"].map(hex),
  beeBody: hex("#171a2b"),
  beeBand: hex("#ffd83d"),
  beeWing: hex("#e7f1fb"),
};

function skyLayer(W: number, H: number, px: number, mobile: boolean): Raster {
  const r = new Raster(W, H);
  const k = mobile ? 1.25 : 1;
  const stops = SKY_STOPS.map((s) => s * k);
  for (let y = 0; y < H; y++) {
    const yc = y * px;
    let i = stops.length - 1;
    for (let s = 0; s < stops.length - 1; s++) {
      if (yc < stops[s + 1]) {
        i = s;
        break;
      }
    }
    const span = i < stops.length - 1 ? stops[i + 1] - stops[i] : 1;
    const frac = i < stops.length - 1 ? (yc - stops[i]) / span : 0;
    for (let x = 0; x < W; x++) {
      // dither only the last quarter of each band into the next one
      const next = frac > 0.72 && bayer(x, y) < (frac - 0.72) / 0.28;
      r.set(x, y, SKY[Math.min(SKY.length - 1, i + (next ? 1 : 0))]);
    }
  }
  return r;
}

function hillsAndCity(r: Raster, W: number, H: number, hy: number, cityFrom: number, cityTo: number, towerAt: number, rand: () => number, seed: number) {
  const scale = Math.max(0.7, H / 210);
  // far row of buildings (hazy), then a nearer, darker row
  for (const [color, minH, varH, step] of [
    [P.cityFar, 6, 14, 0],
    [P.cityNear, 3, 9, 2],
  ] as const) {
    let x = cityFrom + step;
    while (x < cityTo) {
      const bw = 3 + Math.floor(rand() * 5);
      const bh = Math.round((minH + rand() * varH) * scale);
      r.rect(x, hy - bh, bw, bh + 6, color);
      for (let yy = hy - bh + 2; yy < hy - 1; yy += 2)
        for (let xx = x + 1; xx < x + bw - 1; xx += 2) if (hash2(xx, yy, seed) < 0.38) r.set(xx, yy, P.window);
      x += bw + (rand() < 0.25 ? 1 : 0);
    }
  }
  // one tall tower with a spire
  const th = Math.round(30 * scale);
  r.rect(towerAt - 2, hy - th, 5, th + 6, P.cityTower);
  r.rect(towerAt - 1, hy - th - 4, 3, 4, P.cityTower);
  r.rect(towerAt, hy - th - Math.round(9 * scale), 1, Math.round(9 * scale) - 4, P.cityTower);
  for (let yy = hy - th + 2; yy < hy - 2; yy += 3) r.rect(towerAt - 1, yy, 3, 1, P.window);

  // a line of far trees along the horizon
  for (let x = -2; x < W + 2; x += 2 + Math.floor(rand() * 4)) {
    const rad = 1.5 + rand() * 2.6;
    const cy = hy - rad * 0.5 + rand();
    for (let y = Math.floor(cy - rad); y <= cy + rad; y++)
      for (let xx = Math.floor(x - rad); xx <= x + rad; xx++) {
        const dx = xx - x;
        const dy = y - cy;
        if (dx * dx + dy * dy > rad * rad) continue;
        const v = -(dx / rad) * 0.4 - (dy / rad) * 0.8 + (noise(xx * 0.6, y * 0.6, seed) - 0.5);
        r.set(xx, y, P.farLeaf[Math.max(0, Math.min(3, Math.floor((v + 1) * 2)))]);
      }
  }
  // rolling far hills down to the bottom
  for (let x = 0; x < W; x++) {
    const top = Math.round(hy + 1.5 * Math.sin(x / 17) + 1.2 * Math.sin(x / 7 + 2));
    for (let y = top; y < H; y++) {
      const n = noise(x * 0.18, y * 0.25, seed + 3) + (bayer(x, y) - 0.5) * 0.3;
      r.set(x, y, P.hill[n > 0.62 ? 0 : n > 0.38 ? 1 : 2]);
    }
  }
}

function ground(r: Raster, W: number, H: number, gy: number, seed: number): (x: number) => number {
  const top = (x: number) => Math.round(gy + 2 * Math.sin(x / 31 + 1) + 1.5 * Math.sin(x / 13));
  for (let x = 0; x < W; x++) {
    const t0 = top(x);
    for (let y = t0; y < H; y++) {
      const depth = (y - t0) / Math.max(1, H - t0);
      const n = noise(x * 0.16, y * 0.22, seed) * 0.8 + (bayer(x, y) - 0.5) * 0.35 - depth * 0.55;
      const idx = Math.max(0, Math.min(P.grass.length - 1, Math.floor((n + 0.25) * P.grass.length)));
      r.set(x, y, P.grass[y - t0 < 2 ? Math.min(P.grass.length - 1, idx + 2) : idx]);
    }
    // grass blades poking above the ground line
    if (hash2(x, 7, seed) < 0.35) r.set(x, t0 - 1, P.grass[4]);
    if (hash2(x, 9, seed) < 0.12) r.set(x, t0 - 2, P.grass[5]);
  }
  return top;
}

function path(r: Raster, x0: number, y0: number, x1: number, y1: number, wide: number, seed: number) {
  const steps = Math.max(1, Math.round(x1 - x0));
  for (let s = 0; s <= steps; s++) {
    const t = s / steps;
    const x = x0 + (x1 - x0) * t;
    const y = y0 + (y1 - y0) * (t * t * 0.4 + t * 0.6) + Math.sin(t * Math.PI * 1.4) * 2;
    const w = Math.max(1, Math.round(wide * (1 - t * 0.65)));
    for (let j = -w; j <= w; j++) {
      const yy = Math.round(y + j * 0.5);
      const edge = Math.abs(j) >= w - 0.5;
      const speck = hash2(Math.round(x), yy, seed) < 0.12;
      r.set(x, yy, edge ? P.path[0] : speck ? P.path[2] : P.path[1]);
    }
  }
}

function flowers(r: Raster, x0: number, x1: number, top: (x: number) => number, H: number, count: number, rand: () => number) {
  for (let i = 0; i < count; i++) {
    const x = Math.round(x0 + rand() * (x1 - x0));
    const y = Math.round(top(x) + 3 + rand() * Math.max(1, H - top(x) - 18));
    const c = P.flower[Math.floor(rand() * P.flower.length)];
    r.set(x, y + 1, P.stem);
    r.set(x, y, c);
    if (rand() < 0.4) {
      r.set(x - 1, y, c);
      r.set(x + 1, y, c);
      r.set(x, y - 1, c);
    }
  }
}

function laptop(r: Raster, cx: number, baseY: number, lw: number, lh: number, dh: number): LaptopGeo {
  const x0 = Math.round(cx - lw / 2);
  const hingeY = Math.round(baseY - dh);
  const y0 = hingeY - lh;
  const maxFlare = Math.min(3, Math.max(1, dh - 2));

  // Soft ground shadow beneath the flared base
  for (let i = -maxFlare - 2; i < lw + maxFlare + 2; i++) r.set(x0 + i, baseY, P.shadow);
  for (let i = -maxFlare; i < lw + maxFlare; i++) r.set(x0 + i, baseY + 1, P.shadow);

  // Upright lid with rounded top corners and top-left rim highlight
  for (let y = 0; y < lh; y++) {
    for (let x = 0; x < lw; x++) {
      if ((x === 0 || x === lw - 1) && y === 0) continue;
      const isEdge = x === 0 || y === 0;
      r.set(x0 + x, y0 + y, isEdge ? P.chassisEdge : P.chassis);
    }
  }
  // Centered webcam pixel on top bezel
  r.rect(Math.round(cx) - 1, y0 + 1, 2, 1, P.cam);

  // Cobalt display + inner titlebar + subtle bottom inner shade
  const s: Rect = { x: x0 + 2, y: y0 + 3, w: lw - 4, h: lh - 4 };
  r.rect(s.x, s.y, s.w, s.h, P.screen);
  r.rect(s.x, s.y, s.w, 1, P.screenHi);
  r.rect(s.x, s.y + 1, s.w, 2, P.screenDark);
  r.rect(s.x, s.y + s.h - 1, s.w, 1, P.screenDark);

  // Hinge seam with bright side end-caps
  r.rect(x0, hingeY, lw, 1, P.hinge);
  r.rect(x0 + 1, hingeY, 2, 1, P.chassisEdge);
  r.rect(x0 + lw - 3, hingeY, 2, 1, P.chassisEdge);

  // Angled perspective keyboard deck
  for (let row = 1; row < dh; row++) {
    const isLip = row === dh - 2;
    const isUnder = row === dh - 1;
    const flare = isUnder ? Math.max(1, maxFlare - 1) : Math.min(maxFlare, row);
    const rx0 = x0 - flare;
    const rw = lw + flare * 2;
    const ry = hingeY + row;

    if (isUnder) {
      r.rect(rx0, ry, rw, 1, P.chassis);
      continue;
    }
    if (isLip) {
      r.rect(rx0, ry, rw, 1, P.chassisEdge);
      const notchW = rw >= 30 ? 6 : 4;
      r.rect(Math.round(cx - notchW / 2), ry, notchW, 1, P.hinge);
      continue;
    }

    // Main keyboard deck surface with bevelled edges
    r.rect(rx0, ry, rw, 1, P.chassisMid);
    r.set(rx0, ry, P.chassisEdge);
    r.set(rx0 + rw - 1, ry, P.chassis);

    if (row === 1) {
      for (let kx = rx0 + 3; kx < rx0 + rw - 3; kx += 3) {
        r.rect(kx, ry, 2, 1, P.key);
      }
    } else if (row === 2) {
      const spW = rw >= 30 ? 8 : 6;
      const spX = Math.round(cx - spW / 2);
      for (let kx = rx0 + 2; kx < rx0 + rw - 3; kx += 3) {
        if (kx + 1 >= spX && kx < spX + spW) continue;
        r.rect(kx, ry, 2, 1, P.key);
      }
      r.rect(spX, ry, spW, 1, P.key);
    } else {
      // Palm rest + centered trackpad
      const tpW = rw >= 30 ? 8 : 6;
      const tpX = Math.round(cx - tpW / 2);
      r.rect(tpX, ry, tpW, 1, P.trackpad);
      if (row === 3) r.rect(tpX, ry, tpW, 1, P.chassisEdge);
    }
  }

  return {
    lid: { x: x0, y: y0, w: lw, h: lh },
    screen: s,
    deck: { x: x0 - maxFlare, y: hingeY + 1, w: lw + maxFlare * 2, h: dh - 1 },
  };
}

/** Paper-coloured dissolve: `fromTop` eats down from y0, otherwise up from the bottom. */
function dissolve(r: Raster, W: number, y0: number, rows: number, fromTop: boolean, seed: number, speck: number[]) {
  for (let k = 0; k < rows; k++) {
    const y = fromTop ? y0 + k : y0 - k;
    const t = 1 - k / rows; // 1 at the outer edge, 0 inward
    for (let x = 0; x < W; x++) {
      const n = noise(x * 0.32, y * 0.32, seed) * 0.55 + hash2(x, y, seed + 1) * 0.45;
      if (n < t * 1.25 - 0.2) r.set(x, y, P.paper);
    }
  }
  // a few stray specks just past the edge
  for (let x = 0; x < W; x++) {
    for (let j = 0; j < 3; j++) {
      const y = fromTop ? y0 + j : y0 - j;
      const h = hash2(x, y, seed + 9);
      r.set(x, y, h < 0.035 ? speck[Math.floor(h * 1000) % speck.length] : P.paper);
    }
  }
}

export function drawHero(W: number, H: number, px: number, mobile: boolean, seed = 2026): Scene {
  const rand = seeded(seed);
  const sky = skyLayer(W, H, px, mobile);

  const hy = Math.round(H * (mobile ? 0.64 : 0.6));
  const clouds = new Raster(W, H);
  // keep clouds out of the copy: right half on desktop, below the text on mobile
  const textBottom = Math.round((mobile ? 520 : 400) / px);
  if (mobile) {
    cloud(clouds, W * 0.25, hy - 6, W * 0.5, rand, P.cloud);
    cloud(clouds, W * 0.8, hy - 9, W * 0.42, rand, P.cloud);
    cloud(clouds, W * 0.55, Math.max(textBottom + 10, hy - 22), W * 0.3, rand, P.cloud);
  } else {
    // nothing above the horizon on the left 70 %: that sky is behind the copy
    cloud(clouds, W * 0.74, hy - 2, W * 0.18, rand, P.cloud);
    cloud(clouds, W * 0.86, H * 0.17, W * 0.11, rand, P.cloud);
    cloud(clouds, W * 0.55, H * 0.5, W * 0.08, rand, P.cloud);
    // a low bank of cloud behind the city, below the copy
    for (let x = 0.02; x < 0.62; x += 0.07) cloud(clouds, W * x, Math.max(textBottom + 14, hy - 4), W * (0.07 + rand() * 0.04), rand, P.cloud);
  }

  const far = new Raster(W, H);
  hillsAndCity(far, W, H, hy, mobile ? 0 : Math.round(W * 0.03), mobile ? W : Math.round(W * 0.6), Math.round(W * (mobile ? 0.72 : 0.42)), rand, seed + 1);

  const near = new Raster(W, H);
  const gy = Math.round(H * (mobile ? 0.75 : 0.71));
  const top = ground(near, W, H, gy, seed + 2);
  path(near, 0, gy + 5, W * (mobile ? 0.55 : 0.6), H * 0.9, mobile ? 5 : 7, seed + 4);
  // a small tree on the left, a big one framing the right edge
  const lx = Math.round(W * (mobile ? 0.12 : 0.13));
  trunk(near, lx, gy - H * 0.12, top(lx) + 1, 2, 3, P.bark, seed + 5);
  canopy(near, lx, gy - H * 0.16, H * 0.075, rand, P.leaf, seed + 6);
  if (!mobile) {
    const rx = Math.round(W * 0.92);
    trunk(near, rx, H * 0.05, top(rx) + 2, 9, 14, P.bark, seed + 7);
    canopy(near, rx + 6, H * 0.06, H * 0.2, rand, P.leaf, seed + 8);
    canopy(near, rx - 26, H * 0.02, H * 0.13, rand, P.leaf, seed + 9);
  }
  flowers(near, 0, W, top, H, Math.round(W * 0.18), rand);
  const lw = mobile ? 24 : 32;
  const lh = mobile ? 15 : 19;
  const dh = mobile ? 5 : 6;
  const laptopGeo = laptop(near, Math.round(W * (mobile ? 0.7 : 0.72)), Math.round(H * (mobile ? 0.9 : 0.88)), lw, lh, dh);

  const fg = new Raster(W, H);
  const bushes: [number, number, number][] = mobile
    ? [
        [W * 0.02, H + 2, H * 0.09],
        [W * 0.98, H + 4, H * 0.1],
      ]
    : [
        [W * 0.04, H + 4, H * 0.16],
        [W * 0.22, H + 8, H * 0.09],
        [W * 0.97, H + 2, H * 0.17],
        [W * 0.82, H + 8, H * 0.08],
      ];
  bushes.forEach(([x, y, rad], i) => canopy(fg, x, y, rad, rand, P.leaf, seed + 20 + i));
  for (let x = 0; x < W; x++) {
    if (hash2(x, 3, seed) < 0.3) {
      const h = 2 + Math.floor(hash2(x, 4, seed) * 4);
      for (let j = 0; j < h; j++) fg.set(x, H - 16 - j, P.grass[j > h - 2 ? 5 : 3]);
    }
  }
  dissolve(fg, W, H - 1, mobile ? 12 : 16, false, seed + 30, [P.grass[3], P.grass[4], P.leaf[3]]);

  return { layers: { sky, clouds, far, near, fg }, screen: laptopGeo.screen, laptop: laptopGeo };
}

/** The blue policy band: sky, side trees, ragged paper edges top and bottom. */
export function drawBand(W: number, H: number, px: number, mobile: boolean, seed = 77): Scene {
  const rand = seeded(seed);
  const sky = skyLayer(W, H, px, mobile);

  const clouds = new Raster(W, H);
  cloud(clouds, W * 0.06, H * 0.58, W * (mobile ? 0.3 : 0.13), rand, P.cloud);
  cloud(clouds, W * 0.95, H * 0.36, W * (mobile ? 0.34 : 0.15), rand, P.cloud);
  if (!mobile) {
    cloud(clouds, W * 0.2, H * 0.3, W * 0.05, rand, P.cloud);
    cloud(clouds, W * 0.8, H * 0.74, W * 0.06, rand, P.cloud);
  }

  const near = new Raster(W, H);
  const gy = Math.round(H * 0.9);
  const top = ground(near, W, H, gy, seed + 2);
  if (!mobile) {
    // left: a mound with a path and a tree; right: a tree hanging in from the edge
    for (let x = 0; x < W * 0.26; x++) {
      const t = x / (W * 0.26);
      const yTop = Math.round(H * 0.7 + (gy - H * 0.7) * t * t);
      for (let y = yTop; y < gy + 2; y++) {
        const n = noise(x * 0.2, y * 0.25, seed + 5) + (bayer(x, y) - 0.5) * 0.3;
        near.set(x, y, P.grass[n > 0.65 ? 4 : n > 0.4 ? 3 : 2]);
      }
    }
    path(near, 0, H * 0.78, W * 0.24, gy + 1, 4, seed + 6);
    trunk(near, W * 0.06, H * 0.32, H * 0.76, 4, 6, P.bark, seed + 7);
    canopy(near, W * 0.06, H * 0.3, H * 0.17, rand, P.leaf, seed + 8);
    canopy(near, W * 0.12, H * 0.42, H * 0.09, rand, P.leaf, seed + 9);
    trunk(near, W * 0.985, H * 0.05, top(Math.round(W * 0.985)), 5, 8, P.bark, seed + 10);
    canopy(near, W * 0.97, H * 0.12, H * 0.2, rand, P.leaf, seed + 11);
    canopy(near, W * 0.93, H * 0.84, H * 0.08, rand, P.leaf, seed + 12);
  }
  flowers(near, 0, W, top, H, Math.round(W * 0.06), rand);

  const fg = new Raster(W, H);
  dissolve(fg, W, 0, mobile ? 8 : 12, true, seed + 30, [P.cloud[2], P.grass[4]]);
  dissolve(fg, W, H - 1, mobile ? 8 : 12, false, seed + 31, [P.grass[3], P.grass[4]]);

  return { layers: { sky, clouds, near, fg } };
}

function sunflower(r: Raster, cx: number, cy: number, petalR: number, coreR: number, stemBot: number, seed: number) {
  // leafy curved stalk
  for (let y = Math.round(cy + coreR * 0.4); y <= stemBot; y++) {
    const t = (y - cy) / Math.max(1, stemBot - cy);
    const sx = Math.round(cx + Math.sin(t * 2.1) * 1.4);
    const w = Math.max(1, Math.round(petalR * 0.14));
    for (let dx = -Math.floor(w / 2); dx <= Math.floor(w / 2); dx++) {
      r.set(sx + dx, y, P.leaf[dx < 0 ? 4 : 2]);
    }
    if (Math.abs(t - 0.55) < 0.08 && petalR >= 8) {
      for (let lx = 1; lx <= Math.round(petalR * 0.45); lx++) {
        r.set(sx + lx, y - Math.round(lx * 0.35), P.leaf[4]);
        r.set(sx + lx, y - Math.round(lx * 0.35) + 1, P.leaf[2]);
      }
    }
  }

  // golden ring of notched petals
  const x0 = Math.floor(cx - petalR - 1);
  const x1 = Math.ceil(cx + petalR + 1);
  const y0 = Math.floor(cy - petalR - 1);
  const y1 = Math.ceil(cy + petalR + 1);
  for (let y = y0; y <= y1; y++) {
    for (let x = x0; x <= x1; x++) {
      const dx = x - cx;
      const dy = y - cy;
      const dist = Math.hypot(dx, dy);
      if (dist <= coreR * 0.9 || dist > petalR) continue;
      const angle = Math.atan2(dy, dx);
      const lobe = 0.78 + 0.22 * Math.cos(angle * 16 + seed * 0.1);
      if (dist > petalR * lobe) continue;
      const shade = -(dx * 0.4 + dy * 0.7) / Math.max(1, petalR);
      const n = (hash2(x, y, seed + 13) - 0.5) * 0.35;
      const idx = dist < coreR * 1.28 ? 0 : shade + n > 0.25 ? 3 : shade + n > -0.1 ? 2 : 1;
      r.set(x, y, P.petal[idx]);
    }
  }

  // deep brown textured seed core
  for (let y = Math.floor(cy - coreR); y <= Math.ceil(cy + coreR); y++) {
    for (let x = Math.floor(cx - coreR); x <= Math.ceil(cx + coreR); x++) {
      const d = Math.hypot(x - cx, y - cy);
      if (d > coreR) continue;
      const rim = d > coreR * 0.78;
      const dot = bayer(x, y) > 0.55;
      const cIdx = rim ? (dot ? 2 : 1) : dot ? 3 : 0;
      r.set(x, y, P.seed[cIdx]);
    }
  }
}

/** Sunny sky + pixel meadow + sunflowers card shown in the landing footer. */
export function drawFooterCard(W: number, H: number, seed = 404): Raster {
  const rand = seeded(seed);
  const r = new Raster(W, H);

  // bright stepped sky
  for (let y = 0; y < H; y++) {
    const f = (y / Math.max(1, H * 0.75)) * (P.skyBright.length - 1);
    const i = Math.min(P.skyBright.length - 2, Math.floor(f));
    const frac = f - i;
    for (let x = 0; x < W; x++) {
      const next = frac > 0.55 && bayer(x, y) < (frac - 0.55) / 0.45;
      r.set(x, y, P.skyBright[Math.min(P.skyBright.length - 1, i + (next ? 1 : 0))]);
    }
  }

  cloud(r, W * 0.76, H * 0.22, W * 0.46, rand, P.cloud);
  cloud(r, W * 0.52, H * 0.42, W * 0.3, rand, P.cloud);

  // rolling far green hill + bright meadow
  const hy = Math.round(H * 0.67);
  for (let x = 0; x < W; x++) {
    const hillTop = Math.round(hy - Math.sin((x / Math.max(1, W)) * Math.PI * 1.1 + 0.4) * (H * 0.08));
    for (let y = hillTop; y < H; y++) {
      r.set(x, y, P.hill[y - hillTop < 2 ? 0 : 1]);
    }
  }
  const gy = Math.round(H * 0.71);
  const top = ground(r, W, H, gy, seed + 5);
  flowers(r, 0, W, top, H, Math.round(W * 0.22), rand);

  // hero sunflower top-left + smaller blooms across the meadow
  const hx = Math.round(W * 0.21);
  const hyF = Math.round(H * 0.16);
  const hRad = Math.max(10, Math.round(W * 0.25));
  const hCore = Math.max(4, Math.round(W * 0.11));
  sunflower(r, hx, hyF, hRad, hCore, H, seed + 1);
  sunflower(r, Math.round(W * 0.74), Math.round(H * 0.51), Math.max(5, Math.round(W * 0.095)), Math.max(2, Math.round(W * 0.045)), H, seed + 2);
  sunflower(r, Math.round(W * 0.36), Math.round(H * 0.62), Math.max(4, Math.round(W * 0.075)), Math.max(2, Math.round(W * 0.035)), H, seed + 3);
  sunflower(r, Math.round(W * 0.89), Math.round(H * 0.64), Math.max(3, Math.round(W * 0.065)), Math.max(2, Math.round(W * 0.03)), H, seed + 4);

  // pixel bumblebee resting beside hero core
  const bx = Math.round(hx + hCore * 0.75);
  const by = Math.round(hyF + hCore * 0.18);
  r.rect(bx - 2, by - 3, 2, 2, P.beeWing);
  r.rect(bx, by - 3, 2, 1, P.beeWing);
  r.rect(bx - 2, by - 1, 5, 3, P.beeBody);
  r.rect(bx - 1, by - 1, 1, 3, P.beeBand);
  r.rect(bx + 1, by - 1, 1, 3, P.beeBand);

  return r;
}

/** Dithered bright meadow grass fringe anchored to the bottom page edge. */
export function drawGrassFringe(W: number, H: number, seed = 888): Raster {
  const r = new Raster(W, H);
  for (let y = 0; y < H; y++) {
    for (let x = 0; x < W; x++) r.set(x, y, P.paper);
  }
  const palette = [P.leaf[3], P.leaf[4], P.grass[3], P.grass[4], P.grass[5]];
  for (let x = 0; x < W; x++) {
    const crest = H * 0.52 + Math.sin(x * 0.14) * 1.4 + noise(x * 0.35, 2, seed) * 2.6;
    for (let y = Math.max(0, Math.floor(crest)); y < H; y++) {
      const depth = (y - crest) / Math.max(1, H - crest);
      const tex = noise(x * 0.35, y * 0.35, seed + 7);
      const keep = depth > 0.42 || hash2(x, y, seed + 11) < depth * 2.2;
      if (!keep) continue;
      const ci = Math.min(palette.length - 1, Math.max(0, Math.floor((tex * 0.65 + bayer(x, y) * 0.35) * palette.length)));
      r.set(x, y, palette[ci]);
    }
    // isolated upward grass blade tips and confetti specks
    if (hash2(x, 19, seed + 2) < 0.35) {
      const tipY = Math.max(0, Math.floor(crest - 1 - hash2(x, 23, seed) * 3));
      r.set(x, tipY, palette[4]);
      if (hash2(x, 29, seed) < 0.4 && tipY > 0) r.set(x, tipY - 1, palette[3]);
    }
  }
  return r;
}
