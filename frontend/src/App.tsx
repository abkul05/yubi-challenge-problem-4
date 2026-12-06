import { useCallback, useEffect, useRef, useState } from "react";
import { flushSync } from "react-dom";
import { useOverviewStream } from "./api/client";
import { CallDrawer } from "./components/call/CallDrawer";
import { Sidebar } from "./components/shell/Sidebar";
import { Topbar } from "./components/shell/Topbar";
import { PageHeader, ToastViewport } from "./components/ui";
import { fmtClock, fmtInt } from "./lib/format";
import { isTypingTarget } from "./lib/hooks";
import { go, hashFor, readRoute, ROUTES, type Route } from "./lib/routes";
import { signIn, signOut, useSession } from "./lib/session";
import { Landing } from "./landing/Landing";
import { prefersReducedMotion } from "./landing/motion";
import { Agents } from "./pages/Agents";
import { Benchmark } from "./pages/Benchmark";
import { Calls } from "./pages/Calls";
import { Inspector } from "./pages/Inspector";
import { Ledger } from "./pages/Ledger";
import { LiveCall } from "./pages/LiveCall";
import { Overview } from "./pages/Overview";
import { Policy } from "./pages/Policy";
import { SignIn } from "./pages/SignIn";

/** Run a DOM update as a View Transition when the browser has it and motion is welcome. */
function viewTransition(update: () => void) {
  if ("startViewTransition" in document && !prefersReducedMotion()) {
    document.startViewTransition(() => flushSync(update));
  } else {
    update();
  }
}

const RAIL_KEY = "vg.rail";

export function App() {
  const [route, setRoute] = useState<Route>(readRoute);
  const [callId, setCallId] = useState<string | null>(null);
  const { data, conn, updatedAt } = useOverviewStream();
  const stale = conn === "offline";

  const routeRef = useRef(route);
  const session = useSession();
  const [rail, setRail] = useState(() => {
    try {
      return window.localStorage.getItem(RAIL_KEY) === "1";
    } catch {
      return false;
    }
  });
  const [mobileNav, setMobileNav] = useState(false);
  const menuBtnRef = useRef<HTMLButtonElement>(null);
  const toggleRail = useCallback(() => {
    setRail((r) => {
      try {
        window.localStorage.setItem(RAIL_KEY, r ? "0" : "1");
      } catch {
        /* not persisted */
      }
      return !r;
    });
  }, []);

  /** Programmatic navigation that also changes state in the same transition (sign-in, log-out). */
  const navigate = useCallback((next: Route, alsoDo?: () => void) => {
    viewTransition(() => {
      alsoDo?.();
      routeRef.current = next;
      setRoute(next);
      setCallId(null);
      setMobileNav(false);
      if (window.location.hash !== hashFor(next) && !(next === "home" && !window.location.hash)) {
        window.history.pushState(null, "", hashFor(next));
      }
      window.scrollTo(0, 0);
    });
  }, []);

  // Hash routing; changing page always closes the call drawer. A real page
  // change cross-fades through the View Transitions API where the browser has
  // it and the user has not asked for reduced motion; otherwise it is instant.
  useEffect(() => {
    const on = () => {
      const next = readRoute();
      const changed = next !== routeRef.current;
      routeRef.current = next;
      const apply = () => {
        setRoute(next);
        setCallId(null);
        setMobileNav(false);
        if (changed) window.scrollTo(0, 0);
      };
      if (changed) viewTransition(apply);
      else apply();
    };
    window.addEventListener("hashchange", on);
    return () => window.removeEventListener("hashchange", on);
  }, []);

  // Keys 1–8 switch pages, ignored while typing or with modifiers.
  useEffect(() => {
    const on = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey || isTypingTarget(e.target)) return;
      const n = Number(e.key);
      if (Number.isInteger(n) && n >= 1 && n <= ROUTES.length) go(ROUTES[n - 1].id);
    };
    window.addEventListener("keydown", on);
    return () => window.removeEventListener("keydown", on);
  }, []);

  // The console sits behind the demo sign-in; #/login while signed in goes straight in.
  const gated = route !== "home" && (route === "login" || !session);
  useEffect(() => {
    if (route === "login" && session) navigate("overview");
  }, [route, session, navigate]);

  useEffect(() => {
    const cur = ROUTES.find((r) => r.id === route);
    document.title = gated
      ? "Log in · VACHAN"
      : cur
        ? `${cur.title} · VACHAN`
        : "VACHAN · audits every call your voice agents make";
    document.documentElement.dataset.view = route === "home" ? "landing" : gated ? "signin" : "console";
  }, [route, gated]);

  const openCall = useCallback((id: string) => setCallId(id), []);
  const closeCall = useCallback(() => setCallId(null), []);
  const cur = ROUTES.find((r) => r.id === route) ?? ROUTES[0];

  const meta = (
    <>
      {stale && (
        <span className="pill error" role="status">
          offline{updatedAt ? ` · frozen at ${fmtClock(updatedAt)}` : ""}
        </span>
      )}
      {!stale && data?.traffic.running && (
        <span className="pill">
          <span className="live-dot" aria-hidden="true" />
          generating {fmtInt(data.traffic.rate_cps)} calls/s
        </span>
      )}
      {!stale && data && !data.ledger_summary.ok && <span className="pill halt">■ ledger chain broken at #{data.ledger_summary.first_bad_seq}</span>}
    </>
  );

  if (route === "home") {
    return (
      <>
        <Landing data={data} conn={conn} openCall={openCall} session={session} onLogout={() => signOut()} />
        {callId && <CallDrawer callId={callId} onClose={closeCall} />}
        <ToastViewport />
      </>
    );
  }

  if (gated) {
    const next: Route = route === "login" ? "overview" : route;
    return (
      <>
        <SignIn onSignIn={(name) => navigate(next, () => signIn(name))} onBack={() => navigate("home")} />
        <ToastViewport />
      </>
    );
  }

  return (
    <div className={`app ${rail ? "is-rail" : ""}`}>
      <a className="sr-only" href="#main">
        Skip to content
      </a>
      <Sidebar
        route={route}
        data={data}
        conn={conn}
        updatedAt={updatedAt}
        rail={rail}
        onToggleRail={toggleRail}
        mobileOpen={mobileNav}
        onCloseMobile={() => {
          setMobileNav(false);
          menuBtnRef.current?.focus();
        }}
      />
      <main className="main" id="main">
        {session && (
          <Topbar
            route={route}
            session={session}
            menuOpen={mobileNav}
            menuBtnRef={menuBtnRef}
            onMenuOpen={() => setMobileNav((o) => !o)}
            onWebsite={() => navigate("home")}
            onLogout={() => navigate("home", signOut)}
          />
        )}
        <div key={route} className={`page ${stale ? "is-stale" : ""}`}>
          <PageHeader title={cur.title} description={cur.description} actions={meta} />
          {route === "overview" && <Overview data={data} stale={stale} updatedAt={updatedAt} openCall={openCall} />}
          {route === "calls" && <Calls openCall={openCall} />}
          {route === "agents" && <Agents />}
          {route === "live" && <LiveCall openCall={openCall} />}
          {route === "inspect" && <Inspector />}
          {route === "ledger" && <Ledger openCall={openCall} />}
          {route === "policy" && <Policy />}
          {route === "benchmark" && <Benchmark />}
        </div>
      </main>
      {callId && <CallDrawer callId={callId} onClose={closeCall} />}
      <ToastViewport />
    </div>
  );
}
