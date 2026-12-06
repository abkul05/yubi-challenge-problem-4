import { monotonePath } from "../../lib/curve";

/**
 * A single-series trend line for a KPI tile. Decorative: the tile states the
 * value in text. The scale starts at zero so small wobbles are not blown up
 * into cliffs; the line draws in once when it mounts.
 */
export function Sparkline({ values, color }: { values: number[]; color: string }) {
  const W = 200;
  const H = 40;
  if (values.length < 2) return <div className="spark spark-empty" aria-hidden="true" />;
  const min = Math.min(0, ...values);
  const max = Math.max(...values);
  const span = max - min || 1;
  const pts = values.map((v, i) => [2 + (i / (values.length - 1)) * (W - 4), H - 4 - ((v - min) / span) * (H - 8)] as const);
  return (
    <svg className="spark" viewBox={`0 0 ${W} ${H}`} preserveAspectRatio="none" aria-hidden="true" focusable="false">
      <path className="draw-in" d={monotonePath(pts)} pathLength={1} fill="none" stroke={color} strokeWidth={2} vectorEffect="non-scaling-stroke" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}
