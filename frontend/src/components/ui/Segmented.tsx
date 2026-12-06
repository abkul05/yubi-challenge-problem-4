import { useLayoutEffect, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import type { ActionName } from "../../api/types";

export interface SegOption<T extends string> {
  value: T;
  label: ReactNode;
  disabled?: boolean;
  count?: ReactNode;
}

/** Mutually exclusive toggle buttons (aria-pressed), arrow keys move selection. */
export function SegmentedControl<T extends string>({
  value,
  options,
  onChange,
  label,
}: {
  value: T;
  options: SegOption<T>[];
  onChange: (v: T) => void;
  label: string;
}) {
  const ref = useRef<HTMLDivElement>(null);
  // A single thumb slides under the selected option.
  const [thumb, setThumb] = useState<{ x: number; w: number; ready: boolean } | null>(null);
  useLayoutEffect(() => {
    const box = ref.current;
    if (!box) return;
    const place = () => {
      const el = box.querySelector<HTMLElement>('button[aria-pressed="true"]');
      if (!el) return setThumb(null);
      setThumb((t) => ({ x: el.offsetLeft, w: el.offsetWidth, ready: t !== null }));
    };
    place();
    const ro = new ResizeObserver(place);
    ro.observe(box);
    return () => ro.disconnect();
  }, [value, options.length]);
  const onKey = (e: KeyboardEvent) => {
    if (e.key !== "ArrowRight" && e.key !== "ArrowLeft") return;
    const enabled = options.filter((o) => !o.disabled);
    const i = enabled.findIndex((o) => o.value === value);
    const next = enabled[(i + (e.key === "ArrowRight" ? 1 : enabled.length - 1)) % enabled.length];
    if (next) {
      onChange(next.value);
      const btn = ref.current?.querySelector<HTMLButtonElement>(`[data-v="${CSS.escape(next.value)}"]`);
      btn?.focus();
    }
    e.preventDefault();
  };
  return (
    <div className={`seg ${thumb ? "has-thumb" : ""}`} role="group" aria-label={label} ref={ref} onKeyDown={onKey}>
      {thumb && <span className={`seg-thumb ${thumb.ready ? "is-ready" : ""}`} aria-hidden="true" style={{ transform: `translateX(${thumb.x}px)`, width: thumb.w }} />}
      {options.map((o) => (
        <button
          key={o.value}
          type="button"
          data-v={o.value}
          aria-pressed={o.value === value}
          disabled={o.disabled}
          tabIndex={o.value === value ? 0 : -1}
          onClick={() => onChange(o.value)}
        >
          {o.label}
          {o.count !== undefined && <span className="count">{o.count}</span>}
        </button>
      ))}
    </div>
  );
}

const STATUS_VAR: Record<ActionName, string> = {
  PASS: "var(--pass)",
  FLAG: "var(--flag)",
  ESCALATE: "var(--escalate)",
  HALT: "var(--halt)",
};

/** Verdict filter chips: "All" plus one chip per verdict, each with ■ + word. */
export function VerdictFilter({ value, onChange }: { value: ActionName | ""; onChange: (v: ActionName | "") => void }) {
  const opts: (ActionName | "")[] = ["", "HALT", "ESCALATE", "FLAG", "PASS"];
  return (
    <div className="filter-chips" role="group" aria-label="Filter by verdict">
      {opts.map((o) => (
        <button key={o || "all"} type="button" className="filter-chip" aria-pressed={value === o} onClick={() => onChange(o)}>
          {o && <span className="badge-sq" aria-hidden="true" style={{ background: STATUS_VAR[o] }} />}
          {o || "All verdicts"}
        </button>
      ))}
    </div>
  );
}
