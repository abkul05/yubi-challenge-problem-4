/**
 * A tiny raster engine for the landing page's original pixel art.
 *
 * Everything is drawn at a low logical resolution into an ImageData buffer and
 * scaled up with `image-rendering: pixelated`, so edges stay crisp at any DPR.
 * Colour changes are stepped bands with ordered (Bayer) dithering, never CSS
 * gradients. All randomness is seeded, so the same viewport always gets the
 * same picture.
 */

export type Rand = () => number;

export function seeded(seed: number): Rand {
  let s = seed >>> 0;
  return () => {
    s = (s + 0x6d2b79f5) >>> 0;
    let t = s;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** "#rrggbb" → packed little-endian ABGR for a Uint32 view over ImageData. */
export function hex(c: string): number {
  const n = parseInt(c.slice(1), 16);
  const r = (n >> 16) & 255;
  const g = (n >> 8) & 255;
  const b = n & 255;
  return ((255 << 24) | (b << 16) | (g << 8) | r) >>> 0;
}

export function hash2(x: number, y: number, seed: number): number {
  let h = (Math.imul(x | 0, 374761393) + Math.imul(y | 0, 668265263) + Math.imul(seed | 0, 1442695041)) | 0;
  h = Math.imul(h ^ (h >>> 13), 1274126177);
  return ((h ^ (h >>> 16)) >>> 0) / 4294967296;
}

/** Smooth 2-D value noise in [0, 1). */
export function noise(x: number, y: number, seed: number): number {
  const xi = Math.floor(x);
  const yi = Math.floor(y);
  const xf = x - xi;
  const yf = y - yi;
  const u = xf * xf * (3 - 2 * xf);
  const v = yf * yf * (3 - 2 * yf);
  const a = hash2(xi, yi, seed);
  const b = hash2(xi + 1, yi, seed);
  const c = hash2(xi, yi + 1, seed);
  const d = hash2(xi + 1, yi + 1, seed);
  return a + (b - a) * u + (c - a) * v + (a - b - c + d) * u * v;
}

const BAYER = [0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5].map((v) => (v + 0.5) / 16);
/** 4×4 ordered-dither threshold in (0, 1). */
export const bayer = (x: number, y: number) => BAYER[(y & 3) * 4 + (x & 3)];

export class Raster {
  readonly w: number;
  readonly h: number;
  readonly img: ImageData;
  readonly px: Uint32Array;

  constructor(w: number, h: number) {
    this.w = Math.max(1, w);
    this.h = Math.max(1, h);
    this.img = new ImageData(this.w, this.h);
    this.px = new Uint32Array(this.img.data.buffer);
  }

  set(x: number, y: number, c: number): void {
    const xi = Math.floor(x);
    const yi = Math.floor(y);
    if (xi < 0 || yi < 0 || xi >= this.w || yi >= this.h) return;
    this.px[yi * this.w + xi] = c;
  }

  get(x: number, y: number): number {
    if (x < 0 || y < 0 || x >= this.w || y >= this.h) return 0;
    return this.px[y * this.w + x];
  }

  rect(x: number, y: number, w: number, h: number, c: number): void {
    for (let j = 0; j < h; j++) for (let i = 0; i < w; i++) this.set(x + i, y + j, c);
  }

  paint(canvas: HTMLCanvasElement): void {
    canvas.width = this.w;
    canvas.height = this.h;
    const ctx = canvas.getContext("2d");
    if (ctx) ctx.putImageData(this.img, 0, 0);
  }
}

interface Circle {
  x: number;
  y: number;
  r: number;
}

/**
 * Light from the top-left over a union of circles: returns -1 (deep shade) to
 * 1 (lit), or null when (x, y) is outside every circle.
 */
export function blobLight(circles: Circle[], x: number, y: number): number | null {
  let best: number | null = null;
  for (const c of circles) {
    const dx = (x - c.x) / c.r;
    const dy = (y - c.y) / c.r;
    if (dx * dx + dy * dy > 1) continue;
    const l = -(dx * 0.45 + dy * 0.9);
    if (best === null || l > best) best = l;
  }
  return best;
}

export function circlesBounds(circles: Circle[]) {
  let x0 = Infinity;
  let y0 = Infinity;
  let x1 = -Infinity;
  let y1 = -Infinity;
  for (const c of circles) {
    x0 = Math.min(x0, c.x - c.r);
    y0 = Math.min(y0, c.y - c.r);
    x1 = Math.max(x1, c.x + c.r);
    y1 = Math.max(y1, c.y + c.r);
  }
  return { x0: Math.floor(x0), y0: Math.floor(y0), x1: Math.ceil(x1), y1: Math.ceil(y1) };
}

/** A puffy cumulus with a flat base, shaded in four steps. */
export function cloud(r: Raster, cx: number, cy: number, wid: number, rand: Rand, pal: number[]): void {
  const n = Math.max(3, Math.round(wid / 7));
  const circles: Circle[] = [];
  for (let i = 0; i < n; i++) {
    const t = i / (n - 1);
    const rad = wid * (0.13 + 0.2 * Math.sin(Math.PI * t)) * (0.85 + rand() * 0.3);
    circles.push({ x: cx + (t - 0.5) * wid * 0.92, y: cy - rad * 0.3 + (rand() - 0.5) * 2, r: rad });
  }
  // a second, higher row of puffs gives the cloud some height
  for (let i = 0; i < Math.max(1, n - 3); i++) {
    const t = (i + 1) / (n - 1);
    const rad = wid * (0.12 + 0.1 * rand());
    circles.push({ x: cx + (t - 0.5) * wid * 0.6, y: cy - wid * (0.16 + 0.08 * rand()), r: rad });
  }
  const base = cy + wid * 0.09;
  const b = circlesBounds(circles);
  for (let y = b.y0; y <= Math.min(b.y1, base); y++) {
    for (let x = b.x0; x <= b.x1; x++) {
      const l = blobLight(circles, x, y);
      if (l === null) continue;
      const lit = l + (base - y < 2 ? -0.5 : 0) + (bayer(x, y) - 0.5) * 0.25;
      r.set(x, y, lit > 0.3 ? pal[0] : lit > -0.05 ? pal[1] : lit > -0.42 ? pal[2] : pal[3]);
    }
  }
}

/** Leafy canopy: union of circles, shaded by light + noise for leaf texture. */
export function canopy(r: Raster, cx: number, cy: number, rad: number, rand: Rand, leaf: number[], seed: number): void {
  const circles: Circle[] = [{ x: cx, y: cy, r: rad }];
  const n = 5 + Math.floor(rand() * 4);
  for (let i = 0; i < n; i++) {
    const a = (i / n) * Math.PI * 2 + rand() * 0.6;
    const d = rad * (0.45 + rand() * 0.35);
    circles.push({ x: cx + Math.cos(a) * d * 1.15, y: cy + Math.sin(a) * d * 0.8, r: rad * (0.45 + rand() * 0.25) });
  }
  const b = circlesBounds(circles);
  for (let y = b.y0; y <= b.y1; y++) {
    for (let x = b.x0; x <= b.x1; x++) {
      const l = blobLight(circles, x, y);
      if (l === null) continue;
      const tex = noise(x * 0.45, y * 0.45, seed) - 0.5;
      const v = l * 0.75 + tex * 0.9 + (bayer(x, y) - 0.5) * 0.3;
      const idx = Math.max(0, Math.min(leaf.length - 1, Math.floor((v + 1) * 0.5 * leaf.length)));
      r.set(x, y, leaf[idx]);
    }
  }
}

/** A tapering trunk with bark stripes and a slight root flare. */
export function trunk(r: Raster, x: number, yTop: number, yBot: number, wTop: number, wBot: number, bark: number[], seed: number): void {
  for (let y = Math.floor(yTop); y <= yBot; y++) {
    const t = (y - yTop) / Math.max(1, yBot - yTop);
    const flare = t > 0.85 ? (t - 0.85) * 18 : 0;
    const w = Math.round(wTop + (wBot - wTop) * t + flare);
    const x0 = Math.round(x - w / 2);
    for (let i = 0; i < w; i++) {
      const f = i / Math.max(1, w - 1);
      const stripe = noise(i * 0.9 + x0 * 0.2, y * 0.18, seed) > 0.62 ? -1 : 0;
      const base = f < 0.25 ? 3 : f < 0.6 ? 2 : f < 0.85 ? 1 : 0;
      r.set(x0 + i, y, bark[Math.max(0, Math.min(bark.length - 1, base + stripe))]);
    }
  }
}
