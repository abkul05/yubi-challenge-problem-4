/**
 * Monotone cubic interpolation (Fritsch–Butland): a smooth curve through
 * every point that never overshoots between two of them, so a smoothed line
 * never shows a value the data does not have. `pts` must have increasing x.
 */
export function monotonePath(pts: readonly (readonly [number, number])[]): string {
  const n = pts.length;
  const f = (p: readonly [number, number]) => `${p[0].toFixed(1)},${p[1].toFixed(1)}`;
  if (n === 0) return "";
  if (n === 1) return `M${f(pts[0])}`;
  if (n === 2) return `M${f(pts[0])}L${f(pts[1])}`;
  const dx: number[] = [];
  const m: number[] = [];
  for (let i = 0; i < n - 1; i++) {
    dx.push(pts[i + 1][0] - pts[i][0]);
    m.push((pts[i + 1][1] - pts[i][1]) / (dx[i] || 1));
  }
  const t: number[] = new Array<number>(n);
  t[0] = m[0];
  t[n - 1] = m[n - 2];
  for (let i = 1; i < n - 1; i++) {
    if (m[i - 1] * m[i] <= 0) {
      t[i] = 0; // a local peak or trough stays flat, so the curve cannot overshoot it
    } else {
      const w1 = 2 * dx[i] + dx[i - 1];
      const w2 = dx[i] + 2 * dx[i - 1];
      t[i] = (w1 + w2) / (w1 / m[i - 1] + w2 / m[i]);
    }
  }
  let d = `M${f(pts[0])}`;
  for (let i = 0; i < n - 1; i++) {
    const h = dx[i] / 3;
    const [x0, y0] = pts[i];
    const [x1, y1] = pts[i + 1];
    d += `C${(x0 + h).toFixed(1)},${(y0 + h * t[i]).toFixed(1)} ${(x1 - h).toFixed(1)},${(y1 - h * t[i + 1]).toFixed(1)} ${f(pts[i + 1])}`;
  }
  return d;
}
