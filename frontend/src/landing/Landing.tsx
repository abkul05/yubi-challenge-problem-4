import { useEffect, useState, type CSSProperties, type ReactNode } from "react";
import { api, useApi, type Conn } from "../api/client";
import type { BenchmarkReport, Overview } from "../api/types";
import { BrandMark, IconChain, IconFile, IconShield } from "../components/ui";
import { fmtInt, fmtUs } from "../lib/format";
import { go } from "../lib/routes";
import type { Session } from "../lib/session";
import { Reveal, scrollToId, useInView, useReducedMotion } from "./motion";
import { Orbit } from "./Orbit";
import { PixelIcon } from "./PixelIcon";
import { PixelGraphic, PixelScene } from "./PixelScene";
import { HaltPreview, InspectPreview, LedgerPreview, PolicyCard } from "./Previews";
import { ProjectUnderstanding } from "./ProjectUnderstanding";
import { WordSearch } from "./WordSearch";

/*
 * The landing page at `/`. Copy is fixed and factual; every number on it comes
 * from the running API. Nothing here decides a verdict: it only shows them.
 */

const SECTIONS = [
  { id: "how", label: "How it works" },
  { id: "proof", label: "Proof" },
  { id: "understanding", label: "Architecture" },
  { id: "policy", label: "Policy" },
  { id: "catches", label: "What it catches" },
];

const vars = (v: Record<string, number | string>) => v as CSSProperties;

export function Landing({
  data,
  conn,
  openCall,
  session,
  onLogout,
}: {
  data: Overview | null;
  conn: Conn;
  openCall: (id: string) => void;
  session: Session | null;
  onLogout: () => void;
}) {
  const bench = useApi(() => api.benchmark(), []);
  const report: BenchmarkReport | null = bench.data?.report ?? null;

  return (
    <div className="landing">
      <a className="sr-only" href="#l-main" onClick={(e) => (e.preventDefault(), scrollToId("how"))}>
        Skip to content
      </a>
      <LandingNav session={session} onLogout={onLogout} />
      <Hero />
      <main id="l-main">
        <Facts bench={bench} />
        <HowItWorks data={data} />
        <ProofRows data={data} openCall={openCall} />
        <ProjectUnderstanding data={data} benchmark={report} />
        <PolicyBand openSessions={conn === "offline" ? undefined : data?.metrics.open_sessions} />
        <Catches />
        <FinalCta />
      </main>
      <Footer />
    </div>
  );
}

// ------------------------------------------------------------------ nav

function LandingNav({ session, onLogout }: { session: Session | null; onLogout: () => void }) {
  const [solid, setSolid] = useState(false);
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState<string | null>(null);

  useEffect(() => {
    const on = () => setSolid(window.scrollY > 24);
    on();
    window.addEventListener("scroll", on, { passive: true });
    return () => window.removeEventListener("scroll", on);
  }, []);

  // The section crossing the middle of the viewport is the current one.
  useEffect(() => {
    const inView = new Set<string>();
    const io = new IntersectionObserver(
      (entries) => {
        for (const e of entries) (e.isIntersecting ? inView.add(e.target.id) : inView.delete(e.target.id));
        setActive(SECTIONS.find((s) => inView.has(s.id))?.id ?? null);
      },
      { rootMargin: "-45% 0px -50% 0px" },
    );
    for (const s of SECTIONS) {
      const el = document.getElementById(s.id);
      if (el) io.observe(el);
    }
    return () => io.disconnect();
  }, []);

  useEffect(() => {
    if (!open) return;
    const on = (e: KeyboardEvent) => e.key === "Escape" && setOpen(false);
    window.addEventListener("keydown", on);
    return () => window.removeEventListener("keydown", on);
  }, [open]);

  const jump = (id: string) => {
    setOpen(false);
    scrollToId(id);
  };

  return (
    <header className={`l-nav ${solid || open ? "is-solid" : ""} ${open ? "is-open" : ""}`}>
      <div className="l-nav-in">
        <button type="button" className="l-brand" onClick={() => window.scrollTo({ top: 0, behavior: "smooth" })} aria-label="VACHAN, back to top">
          <span className="brand-mark">
            <BrandMark />
          </span>
          <span className="l-brand-name">VACHAN</span>
        </button>
        <nav className="l-links" aria-label="Page sections">
          {SECTIONS.map((s) => (
            <button key={s.id} type="button" className={active === s.id ? "on" : ""} aria-current={active === s.id ? "location" : undefined} onClick={() => jump(s.id)}>
              {s.label}
            </button>
          ))}
        </nav>
        <div className="l-nav-end">
          {session ? (
            <button type="button" className="l-btn l-btn-quiet l-nav-cta" onClick={onLogout} title={`Signed in as ${session.name}`}>
              Log out
            </button>
          ) : (
            <button type="button" className="l-btn l-btn-quiet l-nav-cta" onClick={() => go("login")}>
              Log in
            </button>
          )}
          <button type="button" className="l-btn l-btn-ink l-nav-cta" onClick={() => go("overview")}>
            Open console
          </button>
          <button type="button" className="l-menu" aria-expanded={open} aria-controls="l-sheet" aria-label={open ? "Close menu" : "Open menu"} onClick={() => setOpen((o) => !o)}>
            <span />
            <span />
          </button>
        </div>
      </div>
      <div id="l-sheet" className="l-sheet" hidden={!open}>
        {SECTIONS.map((s) => (
          <button key={s.id} type="button" onClick={() => jump(s.id)}>
            {s.label}
          </button>
        ))}
        <button
          type="button"
          onClick={() => {
            setOpen(false);
            if (session) onLogout();
            else go("login");
          }}
        >
          {session ? `Log out (${session.name})` : "Log in"}
        </button>
        <button type="button" className="l-btn l-btn-ink" onClick={() => go("overview")}>
          Open console
        </button>
      </div>
    </header>
  );
}

// ------------------------------------------------------------------ hero

function Hero() {
  return (
    <PixelScene variant="hero" className="l-hero">
      <div className="l-hero-in">
        <div className="l-hero-copy">
          <p className="l-kicker">VACHAN · Compliance auditor for AI voice agents</p>
          <h1>VACHAN audits every call your voice agents make.</h1>
          <p className="l-lede">
            An independent auditor that checks each turn as it is spoken, halts a call the moment it crosses a line, and writes every verdict to a
            tamper-evident ledger.
          </p>
          <div className="l-ctas">
            <button type="button" className="l-btn l-btn-white l-btn-lg" onClick={() => go("overview")}>
              Open the console
            </button>
            <button type="button" className="l-btn l-btn-blue l-btn-lg" onClick={() => go("live")}>
              Watch a live call
            </button>
          </div>
        </div>
      </div>
    </PixelScene>
  );
}

// ------------------------------------------------------------------ facts

function Facts({ bench }: { bench: ReturnType<typeof useApi<import("../api/types").BenchmarkStatus>> }) {
  const { ref } = useInView<HTMLElement>("0px 0px 20% 0px");
  const status = bench.data;
  const rep = status?.report;
  const d = rep?.day_replay;
  const source = status?.report_source === "live" ? "the last benchmark run in the console" : "the last make run report";

  return (
    <section ref={ref} className="l-facts" aria-label="Measured results">
      <div className="l-wrap">
        {d ? (
          <>
            <p className="l-facts-cap">
              From {source}. Synthetic traffic, so read these as an upper bound, not field accuracy.
            </p>
            <dl className="l-facts-row">
              <Fact i={0} value={fmtInt(d.calls)} label="calls replayed in one simulated day" />
              <Fact i={1} value={fmtUs(d.latency_us_per_call.p50)} label="median audit time per call" />
              {d.breaker && <Fact i={2} value={`${fmtInt(d.breaker.rogue_quarantined)} of ${fmtInt(d.breaker.rogue_agents)}`} label="rogue agent builds quarantined" />}
              <Fact i={3} value={`${fmtInt(d.clean_calls_flagged)} of ${fmtInt(d.clean_calls)}`} label="clean calls flagged" />
            </dl>
          </>
        ) : (
          <p className="l-facts-cap">
            {bench.error
              ? "Start the auditor with make serve to see measured results here."
              : status && !rep
                ? "No benchmark report yet. Run make run, or start one from the Benchmark page."
                : " "}
          </p>
        )}
      </div>
    </section>
  );
}

function Fact({ value, label, i }: { value: string; label: string; i: number }) {
  return (
    <div className="l-fact" style={vars({ "--d": i })}>
      <dt>{label}</dt>
      <dd className="num">{value}</dd>
    </div>
  );
}

// ------------------------------------------------------------------ how it works

function HowItWorks({ data }: { data: Overview | null }) {
  const pol = useApi(() => api.policy(), [], 30000);
  const ml = pol.data?.compiled_summary.enforcement.ml_halt_confidence;

  return (
    <section id="how" className="l-section l-how">
      <div className="l-wrap">
        <Reveal className="l-head">
          <p className="l-eyebrow">How it works</p>
          <h2>
            One auditor between your agent and the customer. <span className="soft">Every turn passes seven layers before it gets a verdict.</span>
          </h2>
        </Reveal>
        <Reveal delay={1}>
          <Orbit k={data?.breaker_config.threshold} windowCalls={data?.breaker_config.window} />
        </Reveal>
        <div className="l-cols">
          <Reveal className="l-col" delay={0}>
            <h3>Deterministic first</h3>
            <p>Rules, checksums and the flow FSM run before any model. Same input, same verdict, every time.</p>
          </Reveal>
          <Reveal className="l-col" delay={1}>
            <h3>Humans for the uncertain</h3>
            <p>
              {ml !== undefined
                ? `A critical finding from the classifier alone halts only at confidence ${ml.toFixed(2)} or above. Below that it escalates to a person.`
                : "A critical finding from the classifier alone escalates to a person unless its confidence clears the policy's halt bar."}
            </p>
          </Reveal>
          <Reveal className="l-col" delay={2}>
            <h3>Nothing raw is kept</h3>
            <p>Evidence is redacted before it is stored. The ledger keeps categories and a SHA-256 of the transcript, never the transcript.</p>
          </Reveal>
        </div>
        <Reveal className="l-cta-row">
          <p>Try any sentence against the live rules. Nothing you type is stored.</p>
          <button type="button" className="l-btn l-btn-ink" onClick={() => go("inspect")}>
            Open the Inspector
          </button>
        </Reveal>
      </div>
    </section>
  );
}

// ------------------------------------------------------------------ proof rows

function ProofRows({ data, openCall }: { data: Overview | null; openCall: (id: string) => void }) {
  return (
    <section id="proof" className="l-section l-proof">
      <div className="l-wrap">
        <Reveal className="l-head">
          <p className="l-eyebrow">Proof</p>
          <h2>
            Watch it work on the running auditor. <span className="soft">Each panel below is a live API response, not a mock-up.</span>
          </h2>
        </Reveal>

        <Row
          icon="lens"
          title="Sees through disguises"
          body="Look-alike letters, zero-width characters and spelled-out digits are folded away before any rule runs. This sentence is sent to the auditor when it scrolls into view."
          link="Open the Inspector"
          to={() => go("inspect")}
        >
          <InspectPreview />
        </Row>
        <Row
          icon="phone"
          title="Stops a call mid-sentence"
          body="Verdicts arrive turn by turn. In a live session the first HALT ends the call, and every turn after it is refused."
          link="Open Live call"
          to={() => go("live")}
          flip
        >
          <HaltPreview openCall={openCall} />
        </Row>
        <Row
          icon="chain"
          title="Proves nothing was edited"
          body="Each verdict is hashed together with the one before it, and a Merkle root covers them all. Change one entry and the chain breaks from that point on."
          link="Open the ledger"
          to={() => go("ledger")}
        >
          <LedgerPreview summary={data?.ledger_summary} />
        </Row>
      </div>
    </section>
  );
}

function Row({
  icon,
  title,
  body,
  link,
  to,
  flip,
  children,
}: {
  icon: "lens" | "phone" | "chain";
  title: string;
  body: string;
  link: string;
  to: () => void;
  flip?: boolean;
  children: ReactNode;
}) {
  return (
    <div className={`l-row ${flip ? "flip" : ""}`}>
      <Reveal className="l-row-text">
        <span className="l-icon">
          <PixelIcon name={icon} size={48} />
        </span>
        <h3>{title}</h3>
        <p>{body}</p>
        <button type="button" className="l-link" onClick={to}>
          {link} <span aria-hidden="true">→</span>
        </button>
      </Reveal>
      <Reveal className="l-row-card" delay={1}>
        {children}
      </Reveal>
    </div>
  );
}

// ------------------------------------------------------------------ policy band

const TABS = [
  { label: "Validate", body: "Every edit is compiled and checked first. An invalid file is rejected and the running policy stays in place." },
  { label: "Hot reload", body: "Publishing swaps the policy without a restart. Calls that start afterwards are judged by the new rules." },
  { label: "Pinned per call", body: "A call that is already running finishes on the policy it started with, so no verdict mixes two rule sets." },
];

function PolicyBand({ openSessions }: { openSessions?: number }) {
  const [tab, setTab] = useState(0);
  const [held, setHeld] = useState(false);
  const { ref, visible } = useInView<HTMLElement>("0px");
  const reduced = useReducedMotion();

  useEffect(() => {
    if (!visible || reduced || held) return;
    const t = window.setInterval(() => setTab((x) => (x + 1) % TABS.length), 4200);
    return () => window.clearInterval(t);
  }, [visible, reduced, held]);

  const pick = (i: number) => {
    setTab(i);
    setHeld(true);
  };

  return (
    <section ref={ref} id="policy" className="l-band-section">
      <PixelScene variant="band" className="l-band">
        <div className="l-wrap l-band-in">
          <Reveal className="l-band-head">
            <h2>Every rule lives in one policy file.</h2>
            <p>Thresholds, rate bands, calling hours and the order of required disclosures are declared in policies.yaml, never hard-coded.</p>
          </Reveal>
          <Reveal className="l-band-card" delay={1}>
            <div className="l-tabs" role="tablist" aria-label="Policy lifecycle">
              {TABS.map((t, i) => (
                <button
                  key={t.label}
                  type="button"
                  role="tab"
                  id={`ptab-${i}`}
                  aria-selected={tab === i}
                  aria-controls="ppanel"
                  className={`l-tab ${tab === i ? "on" : ""} ${tab === i && visible && !reduced && !held ? "timing" : ""}`}
                  onClick={() => pick(i)}
                >
                  {t.label}
                </button>
              ))}
            </div>
            <div className="l-tabpanel" role="tabpanel" id="ppanel" aria-labelledby={`ptab-${tab}`}>
              <p key={tab} className="l-tab-body">
                {TABS[tab].body}
              </p>
              <PolicyCard tab={tab} openSessions={openSessions} />
              <button type="button" className="l-link" onClick={() => go("policy")}>
                Open the policy editor <span aria-hidden="true">→</span>
              </button>
            </div>
          </Reveal>
        </div>
      </PixelScene>
    </section>
  );
}

// ------------------------------------------------------------------ catches

function Catches() {
  return (
    <section id="catches" className="l-section l-catches">
      <div className="l-wrap">
        <Reveal className="l-head center">
          <p className="l-eyebrow">What it catches</p>
          <h2>
            What it listens for. <span className="soft">Each word maps to the category that catches it.</span>
          </h2>
        </Reveal>
        <Reveal delay={1}>
          <WordSearch />
        </Reveal>
      </div>
    </section>
  );
}

// ------------------------------------------------------------------ close

function FinalCta() {
  return (
    <section className="l-section l-final">
      <div className="l-wrap">
        <Reveal className="l-final-in">
          <h2>Run the whole thing yourself.</h2>
          <p>
            <code>make run</code> runs the test suite, audits the sample calls and replays a 100,000-call day. <code>make serve</code> starts the API and
            this console.
          </p>
          <div className="l-ctas">
            <button type="button" className="l-btn l-btn-ink l-btn-lg" onClick={() => go("overview")}>
              Open the console
            </button>
            <button type="button" className="l-btn l-btn-ghost l-btn-lg" onClick={() => go("benchmark")}>
              See the benchmark
            </button>
          </div>
        </Reveal>
      </div>
    </section>
  );
}

function Footer() {
  return (
    <footer className="l-foot-wrap">
      <div className="l-wrap cf-grid">
        <Reveal className="cf-left">
          <h2 className="cf-title">
            Audit every voice call
            <br />
            <span className="soft">with mathematical certainty</span>
          </h2>

          <nav className="cf-guides" aria-label="Jump to landing section">
            <span className="cf-guides-k">Sections</span>
            {SECTIONS.map((s) => (
              <button key={s.id} type="button" onClick={() => scrollToId(s.id)}>
                {s.label}
              </button>
            ))}
          </nav>

          <div className="cf-cols">
            <ul>
              <li>
                <button type="button" onClick={() => go("overview")}>
                  Overview
                </button>
              </li>
              <li>
                <button type="button" onClick={() => go("calls")}>
                  Calls
                </button>
              </li>
              <li>
                <button type="button" onClick={() => go("live")}>
                  Live call
                </button>
              </li>
              <li>
                <button type="button" onClick={() => go("inspect")}>
                  Inspector
                </button>
              </li>
            </ul>
            <ul>
              <li>
                <button type="button" onClick={() => go("agents")}>
                  Agent breakers
                </button>
              </li>
              <li>
                <button type="button" onClick={() => go("ledger")}>
                  Audit ledger
                </button>
              </li>
              <li>
                <button type="button" onClick={() => go("policy")}>
                  Policy YAML
                </button>
              </li>
              <li>
                <button type="button" onClick={() => go("benchmark")}>
                  Benchmark
                </button>
              </li>
              <li>
                <a href="/docs">API docs</a>
              </li>
            </ul>
          </div>

          <div className="cf-tiles">
            <a className="cf-tile" href="/docs" aria-label="OpenAPI reference" title="OpenAPI reference (/docs)">
              <IconFile size={15} />
            </a>
            <button type="button" className="cf-tile" onClick={() => go("ledger")} aria-label="Open audit ledger" title="Open audit ledger">
              <IconChain size={15} />
            </button>
          </div>

          <div className="cf-trust">
            <span>Verified with</span>
            <span className="cf-trust-pill">
              <IconShield size={12} />
              Zero-PII
            </span>
            <span>SHA-256 tamper-evident ledger</span>
          </div>

          <div className="cf-meta">
            <p className="cf-brandline">
              <span className="brand-mark">
                <BrandMark size={14} />
              </span>
              <span>VACHAN · Autonomous AI Voice Agent Safety &amp; Invariant Verification</span>
            </p>
            <p>100,000 calls/day scale · Tier-1 rules + Bitmask FSM + Calibrated Tier-2 · Synthetic calls only</p>
          </div>
        </Reveal>

        <Reveal className="cf-right" delay={1}>
          <div className="cf-card">
            <div className="cf-card-stage">
              <PixelGraphic kind="footerCard" px={4} className="cf-card-art" />
              <div className="cf-card-glass">
                <p>
                  <strong>VACHAN is an invariant-first</strong> safety engine designed to audit autonomous voice calls at scale.
                </p>
                <button type="button" className="l-btn l-btn-white cf-card-btn" onClick={() => go("overview")}>
                  Open console
                </button>
              </div>
            </div>
          </div>
        </Reveal>
      </div>

      <div className="cf-grass">
        <PixelGraphic kind="grassFringe" px={4} className="cf-grass-art" />
        <p className="cf-grass-note">Built for deterministic compliance · VACHAN</p>
      </div>
    </footer>
  );
}
