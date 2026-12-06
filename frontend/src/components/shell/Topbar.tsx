import { useEffect, useRef, useState, type RefObject } from "react";
import { fmtClock } from "../../lib/format";
import { isTypingTarget } from "../../lib/hooks";
import { groupOf, ROUTES, type Route } from "../../lib/routes";
import { initials, type Session } from "../../lib/session";
import { IconChevronDown, IconGlobe, IconLogout, IconSearch } from "../ui";

/** Breadcrumb, call search, a link to the website and the signed-in user's menu. */
export function Topbar({
  route,
  session,
  menuOpen,
  menuBtnRef,
  onMenuOpen,
  onWebsite,
  onLogout,
}: {
  route: Route;
  session: Session;
  menuOpen?: boolean;
  menuBtnRef?: RefObject<HTMLButtonElement | null>;
  onMenuOpen?: () => void;
  onWebsite: () => void;
  onLogout: () => void;
}) {
  const info = ROUTES.find((r) => r.id === route);
  const [q, setQ] = useState("");
  const input = useRef<HTMLInputElement>(null);

  // "/" focuses the search, as in most consoles.
  useEffect(() => {
    const on = (e: KeyboardEvent) => {
      if (e.key !== "/" || e.metaKey || e.ctrlKey || e.altKey || isTypingTarget(e.target)) return;
      e.preventDefault();
      input.current?.focus();
    };
    window.addEventListener("keydown", on);
    return () => window.removeEventListener("keydown", on);
  }, []);

  return (
    <header className="topbar">
      {onMenuOpen && (
        <button
          ref={menuBtnRef}
          type="button"
          className="top-menu-btn"
          onClick={onMenuOpen}
          aria-expanded={menuOpen}
          aria-controls="console-sidebar"
          aria-label={menuOpen ? "Close navigation" : "Open navigation"}
        >
          <svg width={16} height={16} viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth={1.6} strokeLinecap="round" aria-hidden="true">
            <path d="M2.5 4.5h11M2.5 8h11M2.5 11.5h11" />
          </svg>
        </button>
      )}
      <nav className="crumbs" aria-label="Breadcrumb">
        <span>{groupOf(route)}</span>
        <span className="sep" aria-hidden="true">
          /
        </span>
        <span className="here" aria-current="page">
          {info?.label}
        </span>
      </nav>
      <form
        className="top-search"
        role="search"
        onSubmit={(e) => {
          e.preventDefault();
          const v = q.trim();
          window.location.hash = `/calls${v ? `?q=${encodeURIComponent(v)}` : ""}`;
          input.current?.blur();
        }}
      >
        <IconSearch size={14} />
        <input ref={input} type="search" value={q} onChange={(e) => setQ(e.target.value)} placeholder="Search calls, agents, categories" aria-label="Search calls" />
        <kbd aria-hidden="true">/</kbd>
      </form>
      <span className="grow" />
      <button type="button" className="btn ghost top-web" onClick={onWebsite} aria-label="Website" title="Website">
        <IconGlobe size={14} />
        <span className="top-web-t">Website</span>
      </button>
      <UserMenu session={session} onWebsite={onWebsite} onLogout={onLogout} />
    </header>
  );
}

function UserMenu({ session, onWebsite, onLogout }: { session: Session; onWebsite: () => void; onLogout: () => void }) {
  const [open, setOpen] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  const btn = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => {
      if (!box.current?.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        setOpen(false);
        btn.current?.focus();
      }
    };
    document.addEventListener("mousedown", onDown);
    window.addEventListener("keydown", onKey);
    box.current?.querySelector<HTMLButtonElement>('[role="menuitem"]')?.focus();
    return () => {
      document.removeEventListener("mousedown", onDown);
      window.removeEventListener("keydown", onKey);
    };
  }, [open]);

  return (
    <div className="user" ref={box}>
      <button ref={btn} type="button" className="user-btn" aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen((o) => !o)}>
        <span className="avatar" aria-hidden="true">
          {initials(session.name)}
        </span>
        <span className="user-name trunc">{session.name}</span>
        <IconChevronDown size={14} />
      </button>
      {open && (
        <div className="user-menu" role="menu" aria-label="Account">
          <div className="user-menu-h">
            <span className="avatar lg" aria-hidden="true">
              {initials(session.name)}
            </span>
            <div className="min-w-0">
              <div className="trunc user-menu-name">{session.name}</div>
              <div className="ink-3">signed in at {fmtClock(session.since)}</div>
            </div>
          </div>
          <p className="user-menu-note">Demo sign-in: it only sets the name shown here. It is not access control; the API is open (DESIGN.md §23).</p>
          <button type="button" role="menuitem" onClick={onWebsite}>
            <IconGlobe size={14} /> Website
          </button>
          <button type="button" role="menuitem" className="danger" onClick={onLogout}>
            <IconLogout size={14} /> Log out
          </button>
        </div>
      )}
    </div>
  );
}
