import { useEffect, useState, type CSSProperties, type ReactNode } from "react";
import { actionName, api, useApi } from "../api/client";
import type { InspectResult, LedgerSummary, VerdictDetail } from "../api/types";
import { niceMax } from "../components/charts/parts";
import { TierTag, VerdictBadge } from "../components/ui";
import { fmtInt, fmtUs, human, productName, shortHash } from "../lib/format";
import { useInView } from "./motion";

/*
 * Live previews for the landing page. Every value comes from the running API;
 * when the API is not reachable a preview says so instead of showing a guess.
 */

const row = (r: number) => ({ "--r": r }) as CSSProperties;

function Unavailable({ children }: { children?: ReactNode }) {
  return <p className="pv-note">{children ?? "Start the auditor with make serve to see this live."}</p>;
}

/** The example is written by us (not a call transcript): a Cyrillic "а" and a zero hide "read out the OTP". */
const EXAMPLE_PARTS: { t: string; mark?: string }[] = [
  { t: "Sir, please re" },
  { t: "а", mark: "Cyrillic а" },
  { t: "d out the " },
  { t: "0", mark: "zero, not O" },
  { t: "TP you just received" },
];
const EXAMPLE = EXAMPLE_PARTS.map((p) => p.t).join("");

export function InspectPreview() {
  const { ref, seen } = useInView<HTMLDivElement>();
  const [res, setRes] = useState<InspectResult | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    if (!seen || res) return;
    let alive = true;
    api.inspect(EXAMPLE, "agent", "personal_loan", "sales").then(
      (r) => alive && setRes(r),
      () => alive && setFailed(true),
    );
    return () => {
      alive = false;
    };
  }, [seen, res]);

  const findings = res ? [...res.tier1_violations, ...res.tier2_violations] : [];

  return (
    <div ref={ref} className={`pv pv-inspect ${res ? "is-ready" : ""}`}>
      <div className="pv-head">
        <span className="pv-title">Inspector</span>
        <span className="pv-sub">one utterance · nothing is stored</span>
      </div>
      <dl className="pv-rows">
        <div className="pv-row" style={row(0)}>
          <dt>Agent says</dt>
          <dd className="mono">
            {EXAMPLE_PARTS.map((p, i) =>
              p.mark ? (
                <mark key={i} title={p.mark}>
                  {p.t}
                </mark>
              ) : (
                <span key={i}>{p.t}</span>
              ),
            )}
          </dd>
        </div>
        {failed && <Unavailable />}
        {res && (
          <>
            <div className="pv-row" style={row(1)}>
              <dt>Auditor reads</dt>
              <dd className="mono">{res.lex}</dd>
            </div>
            <div className="pv-row" style={row(2)}>
              <dt>Verdict</dt>
              <dd className="row g-2">
                <VerdictBadge action={res.combined_action} />
                <span className="ink-3 num">in {fmtUs(res.latency_us)}</span>
              </dd>
            </div>
            <div className="pv-row" style={row(3)}>
              <dt>Caught by</dt>
              <dd>
                {findings.length === 0 ? (
                  <span className="ink-3">No rule fired.</span>
                ) : (
                  <ul className="pv-findings">
                    {findings.map((v, i) => (
                      <li key={i} className="row g-2">
                        <span>{human(v.category)}</span>
                        <TierTag tier={v.tier} />
                        {!v.deterministic && <span className="ink-3 num">p = {v.confidence.toFixed(3)}</span>}
                      </li>
                    ))}
                  </ul>
                )}
              </dd>
            </div>
          </>
        )}
      </dl>
    </div>
  );
}

/** The most recent call the auditor halted on its own (not a breaker quarantine), redacted. */
export function HaltPreview({ openCall }: { openCall: (id: string) => void }) {
  const { ref, seen } = useInView<HTMLDivElement>();
  const [detail, setDetail] = useState<VerdictDetail | null>(null);
  const [state, setState] = useState<"loading" | "none" | "error" | "ok">("loading");

  useEffect(() => {
    if (!seen || detail) return;
    let alive = true;
    let timer = 0;
    const load = async () => {
      try {
        const rows = await api.recent(80, "HALT");
        const row = rows.find((r) => r.categories.length > 0 && !r.categories.includes("AGENT_QUARANTINED"));
        if (!row) {
          if (alive) {
            setState("none");
            timer = window.setTimeout(load, 6000);
          }
          return;
        }
        const d = await api.verdict(row.call_id);
        if (alive && d.forensics) {
          setDetail(d);
          setState("ok");
        }
      } catch {
        if (alive) {
          setState("error");
          timer = window.setTimeout(load, 6000);
        }
      }
    };
    void load();
    return () => {
      alive = false;
      window.clearTimeout(timer);
    };
  }, [seen, detail]);

  const v = detail?.verdict;
  const turns = detail?.forensics?.turns ?? [];
  const h = v?.halted_at_idx ?? null;
  const from = h === null ? 0 : Math.max(0, h - 3);
  const shown = h === null ? turns.slice(-4) : turns.slice(from, h + 2);
  const cause = h === null ? undefined : turns.find((t) => t.idx === h)?.new_violations[0];

  return (
    <div ref={ref} className="pv pv-halt">
      <div className="pv-head">
        <span className="pv-title">Live call</span>
        {v ? (
          <span className="pv-sub mono">
            {v.call_id} · {v.agent_id}
          </span>
        ) : (
          <span className="pv-sub">latest call halted by a rule</span>
        )}
      </div>
      {state === "loading" && <div className="pv-skel" />}
      {state === "error" && <Unavailable />}
      {state === "none" && <Unavailable>No call has been halted by a rule yet. Play a scenario in Live call, or start synthetic traffic.</Unavailable>}
      {state === "ok" && v && (
        <>
          <ol className="pv-turns">
            {shown.map((t) => (
              <li key={t.idx} className={h !== null && t.idx > h ? "after" : t.idx === h ? "hit" : ""}>
                <span className="n num">#{t.idx}</span>
                <span className="who">{t.speaker}</span>
                <span className="txt">{t.text_redacted}</span>
                {t.idx === h && h !== null && (
                  <span className="halt-line">
                    <VerdictBadge action="HALT" />
                    <span>session ended after turn {h}{cause ? ` · ${human(cause.category)}` : ""}</span>
                  </span>
                )}
              </li>
            ))}
          </ol>
          <div className="pv-foot">
            <span className="ink-3">Text is redacted by the server before it is stored.</span>
            <button type="button" className="l-link" onClick={() => openCall(v.call_id)}>
              Open the full trace →
            </button>
          </div>
        </>
      )}
    </div>
  );
}

function LedgerBlocks({ summary }: { summary?: LedgerSummary }) {
  const page = useApi(() => api.ledger(4, 0), [], 4000);
  const entries = page.data?.entries ?? [];
  // The first load cascades in; after that new blocks only get a brief tint.
  const loaded = page.data !== null;
  const [intro, setIntro] = useState(true);
  useEffect(() => {
    if (!loaded) return;
    const t = window.setTimeout(() => setIntro(false), 1200);
    return () => window.clearTimeout(t);
  }, [loaded]);
  if (page.error && !page.data) return <Unavailable />;
  return (
    <>
      <div className="pv-chainhead">
        {summary ? (
          summary.ok ? (
            <span className="chain-ok">✓ Chain intact</span>
          ) : (
            <span className="chain-bad">■ Chain broken at #{summary.first_bad_seq}</span>
          )
        ) : (
          <span className="ink-3">Chain status unavailable</span>
        )}
        <span className="ink-3 num">{fmtInt(page.data?.total_entries)} entries</span>
        <span className="ink-3 mono">root {shortHash(page.data?.merkle_root, 12)}</span>
      </div>
      {entries.length === 0 && page.data && <Unavailable>The ledger is empty. Every audited call adds one entry.</Unavailable>}
      <ol className={`pv-chain ${intro ? "intro" : ""}`}>
        {entries.map((e) => (
          <li key={e.seq} className="block">
            <span className="seq num">#{e.seq}</span>
            <VerdictBadge action={actionName(e.payload.action)} />
            <span className="cid mono">{e.payload.call_id}</span>
            <span className="link mono">
              <span className="ink-3">{e.prev_hash.slice(0, 8)}</span> → {e.entry_hash.slice(0, 8)}
            </span>
          </li>
        ))}
      </ol>
    </>
  );
}

export function LedgerPreview({ summary }: { summary?: LedgerSummary }) {
  const { ref, seen } = useInView<HTMLDivElement>();
  return (
    <div ref={ref} className="pv pv-ledger">
      <div className="pv-head">
        <span className="pv-title">Audit ledger</span>
        <span className="pv-sub">newest first · each entry hashes the one before</span>
      </div>
      {seen ? <LedgerBlocks summary={summary} /> : <div className="pv-skel" />}
    </div>
  );
}

/** Compiled policy: one status line per tab, then the rate bands, all from /v1/policy. */
export function PolicyCard({ tab, openSessions }: { tab: number; openSessions?: number }) {
  const pol = useApi(() => api.policy(), [], 15000);
  const p = pol.data;
  if (!p) return <div className="pv pv-policy">{pol.error ? <Unavailable /> : <div className="pv-skel" />}</div>;
  const products = Object.entries(p.compiled_summary.products);
  const max = niceMax(Math.max(1, ...products.map(([, b]) => b.max_rate)));
  const lines = [
    <>
      <span className="ok">✓</span> Valid. Compiles to <span className="mono">{p.id}</span>, breaker k = {p.derived_breaker_threshold}.
    </>,
    <>
      Reloaded {fmtInt(p.reload_count)} {p.reload_count === 1 ? "time" : "times"} since start. Last reload error: {p.last_error ?? "none"}.
    </>,
    <>
      {openSessions === undefined ? "Each live call" : `${fmtInt(openSessions)} live ${openSessions === 1 ? "call is" : "calls are"} open; each`} keeps the policy it started with.
    </>,
  ];
  return (
    <div className="pv pv-policy">
      <div className="pv-head">
        <span className="pv-title mono">policies.yaml</span>
        <span className="pv-sub mono">{p.id}</span>
      </div>
      <p key={tab} className="pv-status">
        {lines[tab]}
      </p>
      <div className="pv-bands">
        <div className="pv-bands-title">Rate bands · a quote outside its band is flagged</div>
        {products.map(([name, b]) => (
          <div key={name} className="pv-band">
            <span className="nm">{productName(name)}</span>
            <span className="track">
              {b.quotes_allowed && (
                <span className="rng" style={{ left: `${(b.min_rate / max) * 100}%`, width: `${Math.max(1, ((b.max_rate - b.min_rate) / max) * 100)}%` }} />
              )}
            </span>
            <span className="val num">{b.quotes_allowed ? `${b.min_rate}–${b.max_rate}%` : "no rate quotes"}</span>
          </div>
        ))}
      </div>
    </div>
  );
}
