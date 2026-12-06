import type { CSSProperties, ReactNode } from "react";
import { Sparkline } from "../charts/Sparkline";
import { Skeleton } from "./States";

export function KpiRow({ cols, children, label }: { cols: number; children: ReactNode; label?: string }) {
  return (
    <div className={`kpi-row cols-${cols}`} role="group" aria-label={label ?? "Key figures"} style={{ "--kpi-cols": cols } as CSSProperties}>
      {children}
    </div>
  );
}

export interface KpiTileProps {
  label: string;
  value: ReactNode;
  unit?: ReactNode;
  sub?: ReactNode;
  delta?: ReactNode;
  /** "text" for words (Intact), "hash" for long hex. Default renders mono numbers. */
  kind?: "number" | "text" | "hash";
  loading?: boolean;
  /** Last value from a dead connection: rendered greyed, never as live. */
  stale?: boolean;
  title?: string;
  /** Optional trend from an API series (e.g. the last 60 s), drawn under the value. */
  spark?: { values: number[]; color: string };
}

export function KpiTile({ label, value, unit, sub, delta, kind = "number", loading, stale, title, spark }: KpiTileProps) {
  return (
    <div className={`kpi ${stale ? "is-stale" : ""} ${spark ? "has-spark" : ""}`} title={title}>
      <div className="micro">{label}</div>
      {loading ? (
        <>
          <Skeleton w="60%" h={26} />
          <Skeleton w="80%" h={12} />
        </>
      ) : (
        <>
          <div className={`kpi-value ${kind === "number" ? "" : kind}`}>
            <span className="trunc">{value}</span>
            {unit && <span className="unit">{unit}</span>}
            {delta && <span className="kpi-delta">{delta}</span>}
          </div>
          {sub !== undefined && <div className="kpi-sub">{sub}</div>}
          {spark && <Sparkline values={spark.values} color={stale ? "var(--ink-4)" : spark.color} />}
        </>
      )}
    </div>
  );
}
