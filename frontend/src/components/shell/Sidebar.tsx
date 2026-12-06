import { useEffect, useLayoutEffect, useRef, useState, type ReactElement } from "react";
import type { Conn } from "../../api/client";
import type { Overview } from "../../api/types";
import { fmtClock } from "../../lib/format";
import { go, NAV, ROUTES, type Route } from "../../lib/routes";
import {
  BrandMark,
  HashText,
  IconBars,
  IconChain,
  IconChevronLeft,
  IconClose,
  IconFile,
  IconGrid,
  IconRows,
  IconScan,
  IconShield,
  IconWave,
  Tooltip,
} from "../ui";

const CONN_LABEL: Record<Conn, string> = { connecting: "connecting", live: "live", polling: "polling", offline: "offline" };

const ICON: Partial<Record<Route, (p: { size?: number }) => ReactElement>> = {
  overview: IconGrid,
  calls: IconRows,
  agents: IconShield,
  live: IconWave,
  inspect: IconScan,
  ledger: IconChain,
  policy: IconFile,
  benchmark: IconBars,
};

export function Sidebar({
  route,
  data,
  conn,
  updatedAt,
  rail,
  onToggleRail,
  mobileOpen = false,
  onCloseMobile,
}: {
  route: Route;
  data: Overview | null;
  conn: Conn;
  updatedAt: number | null;
  rail: boolean;
  onToggleRail: () => void;
  mobileOpen?: boolean;
  onCloseMobile?: () => void;
}) {
  const open = data?.breakers_summary.open ?? 0;
  const ledgerBroken = data ? !data.ledger_summary.ok : false;
  const offline = conn === "offline";
  const navRef = useRef<HTMLElement>(null);
  const closeRef = useRef<HTMLButtonElement>(null);
  const [mark, setMark] = useState<{ y: number; h: number; ready: boolean } | null>(null);

  useEffect(() => {
    if (!mobileOpen) return;
    closeRef.current?.focus();
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onCloseMobile?.();
    };
    window.addEventListener("keydown", onKey);
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    return () => {
      window.removeEventListener("keydown", onKey);
      document.body.style.overflow = prevOverflow;
    };
  }, [mobileOpen, onCloseMobile]);

  // One highlight slides between items instead of each item drawing its own.
  useLayoutEffect(() => {
    const nav = navRef.current;
    if (!nav) return;
    const place = () => {
      const el = nav.querySelector<HTMLElement>('.nav-item[aria-current="page"]');
      if (!el) return setMark(null);
      setMark((m) => ({ y: el.offsetTop, h: el.offsetHeight, ready: m !== null }));
    };
    place();
    const ro = new ResizeObserver(place);
    ro.observe(nav);
    return () => ro.disconnect();
  }, [route, rail, mobileOpen]);

  const connTip = offline
    ? `API unreachable. Retrying every 2 s.${updatedAt ? ` Last data ${fmtClock(updatedAt)}.` : ""}`
    : conn === "polling"
      ? "Server-sent events dropped; polling /v1/overview every 2 s."
      : "Server-sent events, one snapshot every 0.75 s.";

  return (
    <>
      {mobileOpen && <div className="side-scrim" onClick={onCloseMobile} aria-hidden="true" />}
      <div className={`sidebar-col ${mobileOpen ? "is-open" : ""}`} id="console-sidebar">
        <aside className="sidebar" aria-label="Primary">
          <div className="brand-row">
            <a className="brand" href="#/" aria-label="VACHAN website" title={rail ? "VACHAN website" : undefined}>
              <span className="brand-mark">
                <BrandMark />
              </span>
              <span className="brand-text">
                <span className="brand-name">VACHAN</span>
                <span className="brand-sub">AI voice agent safety</span>
              </span>
            </a>
            <button ref={closeRef} type="button" className="side-close" onClick={onCloseMobile} aria-label="Close menu">
              <IconClose size={16} />
            </button>
          </div>

        <nav className="nav" aria-label="Sections" ref={navRef}>
          {mark && (
            <span className={`nav-mark ${mark.ready ? "is-ready" : ""}`} aria-hidden="true" style={{ transform: `translateY(${mark.y}px)`, height: mark.h }} />
          )}
          {NAV.map((g) => (
            <div key={g.group} role="group" aria-labelledby={`nav-${g.group}`} className="nav-sec">
              <div className="nav-group micro" id={`nav-${g.group}`}>
                <span>{g.group}</span>
              </div>
              {g.items.map((it) => {
                const n = ROUTES.indexOf(it) + 1;
                const Icon = ICON[it.id];
                const badge =
                  it.id === "agents" && open > 0 && !offline ? (
                    <span className="nav-badge" aria-label={`${open} quarantined`}>
                      {open}
                    </span>
                  ) : it.id === "ledger" && ledgerBroken && !offline ? (
                    <span className="nav-badge warn">broken</span>
                  ) : null;
                return (
                  <button
                    key={it.id}
                    type="button"
                    className="nav-item"
                    aria-current={route === it.id ? "page" : undefined}
                    aria-keyshortcuts={String(n)}
                    aria-label={rail ? `${it.label}${badge ? (it.id === "agents" ? `, ${open} quarantined` : ", chain broken") : ""}` : undefined}
                    title={rail ? `${it.label} (${n})` : undefined}
                    onClick={() => {
                      go(it.id);
                      onCloseMobile?.();
                    }}
                  >
                    <span className="nav-ico" aria-hidden="true">
                      {Icon && <Icon size={16} />}
                      {badge && rail && <span className="nav-dot" />}
                    </span>
                    <span className="nav-label trunc">{it.label}</span>
                    {badge ?? (
                      <span className="nav-key" aria-hidden="true">
                        {n}
                      </span>
                    )}
                  </button>
                );
              })}
            </div>
          ))}
        </nav>

        <div className={`side-foot ${offline ? "is-offline" : ""}`}>
          <div>
            <div className="micro side-k">Stream</div>
            <div className="val">
              <Tooltip align="start" content={connTip}>
                <span className={`conn ${conn}`} tabIndex={0} role="status" aria-live="polite">
                  <span className="conn-dot" aria-hidden="true" />
                  <span className="conn-t">{CONN_LABEL[conn]}</span>
                </span>
              </Tooltip>
            </div>
          </div>
          <div className="side-more">
            <div className="micro side-k">Policy</div>
            <div className="val trunc" title={data?.metrics.policy}>
              {data?.metrics.policy ?? "—"}
            </div>
          </div>
          <div className="side-more">
            <div className="micro side-k">Ledger head</div>
            <div className="val">
              <HashText value={data?.metrics.ledger_head} chars={14} label="ledger head hash" align="start" />
            </div>
          </div>
        </div>

        <button type="button" className="rail-toggle" onClick={onToggleRail} aria-pressed={rail} aria-label={rail ? "Expand sidebar" : "Collapse sidebar"} title={rail ? "Expand sidebar" : "Collapse sidebar"}>
          <IconChevronLeft size={14} />
        </button>
      </aside>
    </div>
    </>
  );
}
