import { Fragment, useEffect, useRef, useState, type KeyboardEvent } from "react";
import { actionName, api, ApiError, reportError, useApi } from "../api/client";
import type { ActionName, Preset, SessionState, StreamDecision, TurnForensics, Utterance, Verdict, Violation } from "../api/types";
import { FindingList } from "../components/call/Findings";
import { maskDigits } from "../components/call/Transcript";
import {
  Button,
  Chip,
  EmptyState,
  ErrorState,
  IconArrowRight,
  IconCheck,
  IconPause,
  IconPlay,
  IconReset,
  IconSearch,
  IconStep,
  LinkButton,
  MilestoneStrip,
  NeutralBadge,
  ProbabilityBar,
  SegmentedControl,
  SkeletonRows,
  Toggle,
  VerdictBadge,
} from "../components/ui";
import { fmtUs, human, productName } from "../lib/format";
import { CLASSIFIER_LABELS } from "../lib/labels";
import { toast } from "../lib/toast";

const BLANK: Preset = {
  key: "blank",
  title: "Blank call",
  tag: "OPEN",
  note: "An empty personal-loan sales session. Type agent and customer turns and watch each one get audited, then press End call.",
  transcript: {
    call_id: "lab-blank",
    agent_id: "agent-console",
    product: "personal_loan",
    call_type: "sales",
    started_at: "2026-12-01T11:15:00+05:30",
    utterances: [],
  },
};

const HALTED_409 = "Session is halted — further turns are refused (409)";
const VERDICT_TAGS = ["PASS", "FLAG", "ESCALATE", "HALT"];
const rank = (a: ActionName) => ["PASS", "FLAG", "ESCALATE", "HALT"].indexOf(a);

/** "personal_loan" → "PL"; a scenario's avatar is its product, not a person. */
const initials = (product: string) => {
  const parts = product.split("_").filter(Boolean);
  return (parts.length > 1 ? parts[0][0] + parts[1][0] : product.slice(0, 2)).toUpperCase();
};

/** Offset into the call as m:ss. */
const fmtOffset = (ms: number) => `${Math.floor(ms / 60000)}:${String(Math.floor(ms / 1000) % 60).padStart(2, "0")}`;

/** The scenario's own timestamp, shown as written (no time-zone conversion). */
function fmtStarted(iso: string): string {
  const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}:\d{2})(?::\d{2}(?:\.\d+)?)?(Z|[+-]\d{2}:\d{2})?/.exec(iso);
  if (!m) return iso;
  const month = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"][Number(m[2]) - 1] ?? m[2];
  return `${Number(m[3])} ${month} ${m[1]} · ${m[4]}${m[5] ? ` (UTC${m[5] === "Z" ? "" : m[5]})` : ""}`;
}

const prefersReducedMotion = () => typeof window !== "undefined" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;

interface Turn {
  idx: number;
  speaker: string;
  text: string;
  t: number;
  f?: TurnForensics;
}

export function LiveCall({ openCall }: { openCall: (id: string) => void }) {
  const presets = useApi(() => api.presets(), []);
  const [sel, setSel] = useState<Preset | null>(null);
  const [sid, setSid] = useState<string | null>(null);
  const [fed, setFed] = useState(0);
  const [extra, setExtra] = useState<Utterance[]>([]);
  const [state, setState] = useState<SessionState | null>(null);
  const [violations, setViolations] = useState<Violation[]>([]);
  const [action, setAction] = useState<ActionName | null>(null);
  const [halted, setHalted] = useState<number | null>(null);
  const [final, setFinal] = useState<Verdict | null>(null);
  const [playing, setPlaying] = useState(false);
  const [speed, setSpeed] = useState<"1" | "2" | "4">("2");
  const [strict, setStrict] = useState(true);
  const [draft, setDraft] = useState("");
  const [speaker, setSpeaker] = useState<"agent" | "customer">("agent");
  const [thresholds, setThresholds] = useState<Record<string, number>>({});
  const [query, setQuery] = useState("");
  const [open, setOpen] = useState<number | null>(null);
  const busy = useRef(false);
  const threadRef = useRef<HTMLDivElement>(null);

  const all = presets.data ? [...presets.data, BLANK] : [BLANK];
  const q = query.trim().toLowerCase();
  const shown = q ? all.filter((p) => `${p.title} ${p.note} ${productName(p.transcript.product)} ${p.tag}`.toLowerCase().includes(q)) : all;
  const script = sel ? [...sel.transcript.utterances, ...extra] : [];
  const done = final !== null;

  // Thresholds for the classifier bars come from the policy, never the client.
  const policy = useApi(() => api.policy(), []);
  useEffect(() => {
    if (!policy.data) return;
    setThresholds(Object.fromEntries(policy.data.compiled_summary.semantic_labels.map((l) => [l.label, l.effective_threshold])));
  }, [policy.data]);

  useEffect(() => {
    if (!sel && presets.data?.length) pick(presets.data[0]);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [presets.data]);

  function resetLocal() {
    setSid(null);
    setFed(0);
    setExtra([]);
    setState(null);
    setViolations([]);
    setAction(null);
    setHalted(null);
    setFinal(null);
    setPlaying(false);
    setOpen(null);
    threadRef.current?.scrollTo({ top: 0 });
  }

  function pick(p: Preset) {
    // Changing scenario mid-call deletes the open session on the server.
    if (sid && !final) api.dropSession(sid).catch(() => undefined);
    setSel(p);
    resetLocal();
  }

  async function ensureSession(): Promise<string> {
    if (sid) return sid;
    if (!sel) throw new Error("No scenario selected");
    const t = sel.transcript;
    const id = `${t.call_id}-${Date.now().toString(36)}`;
    await api.openSession({ call_id: id, agent_id: t.agent_id, product: t.product, call_type: t.call_type, started_at: t.started_at }, strict);
    setSid(id);
    return id;
  }

  /** Feed one turn. A strict HALT, or the last scripted turn, closes the call and writes it to the ledger. */
  async function feedOne(u: Utterance, lastScripted = false) {
    if (busy.current) return;
    busy.current = true;
    try {
      const id = await ensureSession();
      let d: StreamDecision;
      try {
        d = await api.feed(id, u);
      } catch (e) {
        if (e instanceof ApiError && e.status === 409) {
          setPlaying(false);
          toast(HALTED_409, "error");
          return;
        }
        throw e;
      }
      const a = actionName(d.action);
      if (d.new_violations.length) setViolations((v) => [...v, ...d.new_violations]);
      setAction((cur) => (cur === null || rank(a) > rank(cur) ? a : cur));
      if (d.session_halted) setHalted((h) => h ?? u.idx);
      setFed(u.idx + 1);
      setState(await api.session(id));
      if ((strict && d.session_halted) || lastScripted) await finish(id);
    } catch (e) {
      setPlaying(false);
      reportError(e);
    } finally {
      busy.current = false;
    }
  }

  async function finish(id = sid) {
    if (!id) return;
    setPlaying(false);
    try {
      const v = await api.closeSession(id);
      setFinal(v);
      setViolations(v.violations);
      setAction(actionName(v.action));
    } catch (e) {
      reportError(e, "Could not close the session");
    }
  }

  const next = () =>
    fed < script.length ? void feedOne(script[fed], sel?.key !== "blank" && extra.length === 0 && fed === script.length - 1) : undefined;

  // Autoplay: one turn per tick until the script ends or a strict HALT.
  useEffect(() => {
    if (!playing) return;
    if (fed >= script.length || (strict && halted !== null)) {
      setPlaying(false);
      return;
    }
    const t = window.setTimeout(next, 1400 / Number(speed));
    return () => window.clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [playing, fed, halted]);

  // Keep the newest audited turn in view inside the thread (never scrolls the page).
  useEffect(() => {
    const c = threadRef.current;
    const el = c?.querySelector<HTMLElement>(`#lc-turn-${fed - 1}`);
    if (!c || !el) return;
    const want = el.offsetTop + el.offsetHeight - c.clientHeight + 72;
    if (want > c.scrollTop) c.scrollTo({ top: want, behavior: prefersReducedMotion() ? "auto" : "smooth" });
  }, [fed, final]);

  function addTurn() {
    if (!draft.trim() || !sel) return;
    const last = script[script.length - 1];
    const u: Utterance = { idx: script.length, speaker, text: draft.trim(), t_offset_ms: last ? last.t_offset_ms + 1500 : 0 };
    setExtra((x) => [...x, u]);
    setDraft("");
    void feedOne(u);
  }

  // Audited turns show the server's redacted text; unaudited turns are digit-masked here.
  const turns: Turn[] = script.map((u) => {
    const f = state?.turns.find((t) => t.idx === u.idx);
    return { idx: u.idx, speaker: u.speaker, text: f ? f.text_redacted : maskDigits(u.text), t: u.t_offset_ms, f };
  });
  const byIdx = new Map<number, Violation[]>();
  for (const v of violations) if (v.utterance_idx !== null) byIdx.set(v.utterance_idx, [...(byIdx.get(v.utterance_idx) ?? []), v]);
  const lastTurn = state?.turns[state.turns.length - 1];
  const canFeed = !!sel && !done && !(strict && halted !== null);
  const scriptDone = fed >= script.length;
  const upcoming = done || (strict && halted !== null) ? [] : turns.slice(fed, fed + 3);
  const timeline = (state?.turns ?? []).filter((t) => t.fsm_events.length > 0 || t.new_violations.length > 0 || t.decision_action !== "PASS");
  const status = done ? "Call ended" : halted !== null ? "Halted" : playing ? "Streaming" : sid ? "Paused" : "Ready";

  const onBubbleKey = (e: KeyboardEvent, t: Turn) => {
    if (t.f && (e.key === "Enter" || e.key === " ")) {
      e.preventDefault();
      setOpen(open === t.idx ? null : t.idx);
    }
  };

  return (
    <div className="lc" aria-label="Live call">
      {/* ---------------------------------------------------------------- scenarios */}
      <aside className="lc-list" aria-label="Scenarios">
        <div className="lc-list-head">
          <div className="lc-pane-title">
            <span>Scenarios</span>
            {presets.data && <span className="lc-count">{all.length}</span>}
          </div>
          <label className="lc-search">
            <IconSearch size={14} />
            <input type="search" placeholder="Search scenarios" aria-label="Search scenarios" value={query} onChange={(e) => setQuery(e.target.value)} />
          </label>
        </div>
        {presets.error && <ErrorState title="Scenarios unavailable" detail={presets.error} onRetry={() => void presets.reload()} />}
        {!presets.data && !presets.error && <SkeletonRows rows={6} label="Loading scenarios" />}
        {presets.data && (
          <ul className="lc-convs">
            {shown.map((p) => {
              const n = p.transcript.utterances.length;
              return (
                <li key={p.key}>
                  <button type="button" className="lc-conv" aria-current={sel?.key === p.key ? "true" : undefined} onClick={() => pick(p)}>
                    <span className="lc-avatar" aria-hidden="true">
                      {p.key === "blank" ? "+" : initials(p.transcript.product)}
                    </span>
                    <span className="lc-conv-main">
                      <span className="lc-conv-top">
                        <span className="lc-conv-name trunc">{p.title.split("(")[0].trim()}</span>
                        <span className="lc-conv-meta">{n ? `${n} turns` : "empty"}</span>
                      </span>
                      <span className="lc-conv-bottom">
                        <span className="lc-conv-preview trunc">{p.note}</span>
                        <span title="Expected outcome">{VERDICT_TAGS.includes(p.tag) ? <VerdictBadge action={p.tag} /> : <NeutralBadge>{p.tag}</NeutralBadge>}</span>
                      </span>
                    </span>
                  </button>
                </li>
              );
            })}
            {shown.length === 0 && <li className="lc-empty">No scenario matches “{query}”.</li>}
          </ul>
        )}
      </aside>

      {/* ---------------------------------------------------------------- conversation */}
      <section className="lc-chat" aria-label="Conversation">
        {sel ? (
          <>
            <header className="lc-chat-head">
              <div className="lc-chat-id">
                <span className="lc-avatar lg" aria-hidden="true">
                  {sel.key === "blank" ? "+" : initials(sel.transcript.product)}
                </span>
                <div className="lc-chat-name">
                  <span className="lc-chat-title trunc">{sel.title}</span>
                  <span className="lc-chat-sub">
                    <span className={`lc-state is-${status.toLowerCase().replace(" ", "-")}`}>
                      <span className="lc-state-dot" aria-hidden="true" />
                      {status}
                    </span>
                    <span className="mono">{sel.transcript.agent_id}</span>
                  </span>
                </div>
              </div>
              <div className="lc-chat-actions">
                <SegmentedControl
                  label="Playback speed"
                  value={speed}
                  onChange={setSpeed}
                  options={[
                    { value: "1", label: "1×" },
                    { value: "2", label: "2×" },
                    { value: "4", label: "4×" },
                  ]}
                />
                <Button size="sm" icon={<IconStep />} onClick={next} disabled={!canFeed || scriptDone || playing}>
                  Step
                </Button>
                <Button size="sm" variant="ghost" icon={<IconReset />} onClick={() => pick(sel)}>
                  Reset
                </Button>
                {playing ? (
                  <Button size="sm" variant="primary" icon={<IconPause />} onClick={() => setPlaying(false)}>
                    Pause
                  </Button>
                ) : (
                  <Button size="sm" variant="primary" icon={<IconPlay />} onClick={() => setPlaying(true)} disabled={!canFeed || scriptDone}>
                    {done ? "Ended" : fed === 0 ? "Play" : "Resume"}
                  </Button>
                )}
              </div>
            </header>

            <div className="lc-thread" ref={threadRef} role="log" aria-label="Transcript, redacted" aria-live="polite">
              <div className="lc-day">
                <span>Call started · {fmtStarted(sel.transcript.started_at)}</span>
              </div>
              <p className="lc-sys">{sel.note}</p>
              {turns.length === 0 && (
                <EmptyState title="No turns yet">Write the first turn below — for example an agent asking for “the six digit code we just sent you”.</EmptyState>
              )}
              {turns.map((t) => {
                const vs = byIdx.get(t.idx) ?? [];
                const pending = t.idx >= fed;
                const after = halted !== null && t.idx > halted;
                const decision = t.f?.decision_action;
                // The bubble's edge takes the turn decision's colour; the decision word sits inside it.
                const cls = ["lc-msg", t.speaker, pending ? "is-pending" : "", after ? "is-after" : "", decision && decision !== "PASS" ? `d-${decision}` : "", t.f ? "is-clickable" : "", open === t.idx ? "is-open" : ""]
                  .filter(Boolean)
                  .join(" ");
                return (
                  <Fragment key={t.idx}>
                    <div id={`lc-turn-${t.idx}`} className={cls}>
                      <div
                        className="lc-bubble"
                        role={t.f ? "button" : undefined}
                        tabIndex={t.f ? 0 : undefined}
                        aria-expanded={t.f ? open === t.idx : undefined}
                        aria-label={`Turn ${t.idx}, ${t.speaker}${pending ? ", not streamed yet" : ""}`}
                        onClick={() => t.f && setOpen(open === t.idx ? null : t.idx)}
                        onKeyDown={(e) => onBubbleKey(e, t)}
                      >
                        <span className="lc-who">{t.speaker === "agent" ? "Agent" : "Customer"}</span>
                        <span className="lc-text">{t.text}</span>
                        {(vs.length > 0 || (t.f && t.f.fsm_events.length > 0)) && (
                          <span className="lc-tags">
                            {t.f?.fsm_events.map((e) => (
                              <Chip key={e} variant="outline">
                                {human(e)}
                              </Chip>
                            ))}
                            {vs.map((v, i) => (
                              <Chip key={`${v.rule_id}-${i}`} variant="strong">
                                {human(v.category)}
                              </Chip>
                            ))}
                          </span>
                        )}
                        <span className="lc-meta">
                          <span className="mono">#{t.idx}</span>
                          <span className="mono">{fmtOffset(t.t)}</span>
                          {decision && decision !== "PASS" && <VerdictBadge action={decision} />}
                          {t.f ? (
                            <span className="lc-tick" title="Audited by the server">
                              <IconCheck size={12} /> audited
                            </span>
                          ) : (
                            <span className="lc-queued">{after ? "not sent" : "queued"}</span>
                          )}
                        </span>
                      </div>
                      {open === t.idx && t.f && (
                        <div className="lc-detail">
                          <div className="stack g-1">
                            <span className="micro">Canonical form (redacted)</span>
                            <span className="mono t-12 break">{t.f.lex_redacted || "—"}</span>
                            {t.f.normalized_changed && <span className="t-12 ink-3">The normaliser rewrote this turn before matching.</span>}
                          </div>
                          <dl className="kv compact">
                            <dt>Rates heard</dt>
                            <dd className="mono t-12">{t.f.rate_quotes.length ? t.f.rate_quotes.map((r) => `${r}%`).join(", ") : "—"}</dd>
                            <dt>Negation vetoes</dt>
                            <dd className="mono t-12">{t.f.suppressed_vetoes.length ? t.f.suppressed_vetoes.join(", ") : "—"}</dd>
                          </dl>
                        </div>
                      )}
                    </div>
                    {halted === t.idx && (
                      <div className="lc-day halt" role="note">
                        <span>
                          <VerdictBadge action="HALT" /> Session halted after turn {t.idx}
                          {strict ? " · later turns are refused" : " · later turns shown for context"}
                        </span>
                      </div>
                    )}
                  </Fragment>
                );
              })}
              {final && (
                <div className="lc-day end">
                  <span>
                    Call ended · written to ledger <span className="mono">#{final.ledger_seq}</span>
                  </span>
                </div>
              )}
            </div>

            {upcoming.length > 0 && (
              <div className="lc-queue" aria-label="Next scripted turns">
                <span className="lc-queue-label micro">Up next</span>
                {upcoming.map((t, i) =>
                  i === 0 ? (
                    <button key={t.idx} type="button" className="lc-queue-row is-next" onClick={next} disabled={!canFeed || playing} title="Stream this turn now">
                      <span className="lc-queue-k mono">#{t.idx}</span>
                      <span className="lc-queue-who">{t.speaker === "agent" ? "Agent" : "Customer"}</span>
                      <span className="lc-queue-t trunc">{t.text}</span>
                      <IconArrowRight size={14} />
                    </button>
                  ) : (
                    <div key={t.idx} className="lc-queue-row">
                      <span className="lc-queue-k mono">#{t.idx}</span>
                      <span className="lc-queue-who">{t.speaker === "agent" ? "Agent" : "Customer"}</span>
                      <span className="lc-queue-t trunc">{t.text}</span>
                    </div>
                  ),
                )}
              </div>
            )}

            <form
              className="lc-compose"
              onSubmit={(e) => {
                e.preventDefault();
                addTurn();
              }}
            >
              <SegmentedControl
                label="Speaker"
                value={speaker}
                onChange={setSpeaker}
                options={[
                  { value: "agent", label: "Agent" },
                  { value: "customer", label: "Customer" },
                ]}
              />
              <input
                className="lc-input"
                aria-label="Next turn"
                placeholder={!scriptDone ? "Play the script first, then add turns" : done ? "Call ended" : "Type a turn and press Enter"}
                value={draft}
                disabled={!canFeed || !scriptDone}
                onChange={(e) => setDraft(e.target.value)}
              />
              <button type="submit" className="lc-send" aria-label="Send turn" disabled={!canFeed || !scriptDone || !draft.trim()}>
                <IconArrowRight size={16} />
              </button>
              <Button variant="secondary" onClick={() => void finish()} disabled={!sid || done}>
                End call
              </Button>
            </form>
          </>
        ) : (
          <div className="p-4">
            <SkeletonRows rows={8} />
          </div>
        )}
      </section>

      {/* ---------------------------------------------------------------- call information */}
      <aside className="lc-info" aria-label="Call information">
        <div className="lc-info-head lc-pane-title">Call information</div>
        {sel && (
          <div className="lc-profile">
            <span className="lc-avatar xl" aria-hidden="true">
              {sel.key === "blank" ? "+" : initials(sel.transcript.product)}
            </span>
            <div className="lc-profile-main">
              <span className="lc-profile-name mono trunc">{sel.transcript.agent_id}</span>
              <span className="t-12 ink-2">
                {productName(sel.transcript.product)} · {sel.transcript.call_type}
              </span>
            </div>
            <dl className="lc-facts">
              <dt>Started</dt>
              <dd>{fmtStarted(sel.transcript.started_at)}</dd>
              <dt>Streamed</dt>
              <dd className="num">
                {fed}/{script.length || "—"} turns
              </dd>
              <dt>Policy</dt>
              <dd className="mono trunc" title={state?.policy}>
                {state?.policy ?? "pinned when the call opens"}
              </dd>
            </dl>
          </div>
        )}

        <section className="lc-sec">
          <div className="lc-sec-head">
            <h3>{done ? "Final verdict" : sid ? "Live decision" : "Verdict"}</h3>
            <Toggle checked={strict} disabled={!!sid} onChange={setStrict} label="Hang up on HALT" title="When on, a HALT ends the session and refuses further turns" />
          </div>
          <div className="row g-3">
            {action ? <VerdictBadge action={action} size="lg" /> : <NeutralBadge>NO TURNS YET</NeutralBadge>}
            <span className="t-12 ink-3 num">{halted !== null ? `halted at #${halted}` : sid ? "no halt" : "press Play"}</span>
          </div>
          {final && (
            <div className="t-12 ink-2 mt-2">
              Ledger <span className="mono">#{final.ledger_seq}</span> · {fmtUs(final.latency_us)} audit time ·{" "}
              <LinkButton onClick={() => openCall(final.call_id)}>Open trace</LinkButton>
            </div>
          )}
        </section>

        <section className="lc-sec">
          <h3>Conversation milestones</h3>
          <MilestoneStrip vertical reached={state?.milestones ?? []} trace={state?.fsm_trace ?? []} />
        </section>

        <section className="lc-sec">
          <h3>Event timeline</h3>
          {timeline.length ? (
            <ol className="lc-timeline">
              {timeline.map((t) => (
                <li key={t.idx} className={t.speaker}>
                  <span className="lc-tl-dot" aria-hidden="true">
                    {t.speaker === "agent" ? "A" : "C"}
                  </span>
                  <div className="lc-tl-body">
                    <span className="lc-tl-head">
                      <b>{t.speaker === "agent" ? "Agent" : "Customer"}</b>
                      <span className="mono">
                        turn #{t.idx} · {fmtOffset(t.t_offset_ms)}
                      </span>
                    </span>
                    <span className="lc-tl-what">
                      {t.decision_action !== "PASS" && <VerdictBadge action={t.decision_action} />}
                      {[...t.fsm_events.map(human), ...t.new_violations.map((v) => human(v.category))].join(" · ") || "decision only"}
                    </span>
                  </div>
                </li>
              ))}
            </ol>
          ) : (
            <p className="t-12 ink-3">Milestones and findings appear here as turns are audited.</p>
          )}
        </section>

        <section className="lc-sec">
          <h3>
            Classifier on last turn {lastTurn && <span className="t-12 ink-3 w-400">#{lastTurn.idx} · {lastTurn.speaker}</span>}
          </h3>
          {lastTurn?.tier2_probs ? (
            <div className="stack g-1">
              {CLASSIFIER_LABELS.map((l) => (
                <ProbabilityBar key={l.key} label={l.name} p={lastTurn.tier2_probs?.[l.key]} threshold={thresholds[l.key]} />
              ))}
              <span className="t-11 ink-3 mt-1">Tick = policy threshold · ▲ = over threshold</span>
            </div>
          ) : (
            <p className="t-12 ink-3">Probabilities appear once a turn is audited.</p>
          )}
        </section>

        <section className="lc-sec flush">
          <h3 className="lc-sec-pad">
            Findings <span className="lc-count">{violations.length}</span>
          </h3>
          {violations.length ? <FindingList items={violations} /> : <p className="t-12 ink-3 lc-sec-pad">{sid ? "No findings so far." : "Press Play to stream the call."}</p>}
        </section>
      </aside>
    </div>
  );
}
