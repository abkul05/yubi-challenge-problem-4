import { useState, type KeyboardEvent } from "react";
import { api, useApi } from "../api/client";
import type { BenchmarkReport, Overview, PolicyInfo } from "../api/types";
import pipelineImg from "../assets/vachan-pipeline-blueprint.jpg";
import redactionImg from "../assets/vachan-redaction-vault.jpg";
import breakerImg from "../assets/vachan-circuit-breaker.jpg";
import { fmtInt, fmtPct, fmtUs, productName, shortHash } from "../lib/format";
import { go } from "../lib/routes";
import { Reveal } from "./motion";

interface PipelineStage {
  id: string;
  step: string;
  name: string;
  module: string;
  tagline: string;
  latencyNote: string;
  summary: string;
  mechanics: string[];
  guarantee: string;
  route: "inspect" | "live" | "agents" | "ledger" | "policy" | "benchmark";
  routeLabel: string;
}

const STAGES: PipelineStage[] = [
  {
    id: "normalise",
    step: "01",
    name: "Adversarial Normaliser",
    module: "engine/TextNormalizer.java",
    tagline: "Canonicalises obfuscated ASR transcripts into two pure text views before any detector executes.",
    latencyNote: "Pure · total on all Unicode",
    summary:
      "Attackers disguise banned phrases with Cyrillic homoglyphs, zero-width spaces, leetspeak, letter-spacing or spelled-out digits. Instead of repeating regex patches per detector, VACHAN transforms every turn once into deterministic `lex` (canonical words & numbers) and `digits` (contiguous digit runs) views.",
    mechanics: [
      "Strips invisible zero-width, bidi control, soft-hyphen and variation-selector codepoints.",
      "Applies Unicode NFKC, then folds visual confusables (Cyrillic, Greek and full-width look-alikes -> ASCII Latin).",
      "Folds in-word leetspeak (0->o, 1->i, 3->e, 4->a, 5->s, 7->t, 8->b, 9->g), collapses spaced letters ('g u a r a n t e e d') and converts spoken numbers ('twenty nine point five') into digits.",
      "Redacts 3+ digit sequences and identifier patterns via `redact()` before any evidence leaves the engine.",
    ],
    guarantee: "Invariant I1 (Totality) & I2 (Redaction): arbitrary UTF-8 input always terminates cleanly and never leaks raw multi-digit identifiers.",
    route: "inspect",
    routeLabel: "Test obfuscated text in Inspector",
  },
  {
    id: "tier1",
    step: "02",
    name: "Tier-1 Deterministic Rules",
    module: "engine/Tier1Scanner.java",
    tagline: "Sub-millisecond checksum, secret solicitation, lexical trie, rate-band and RBI calling-hour checks.",
    latencyNote: "Zero randomness · bit-exact",
    summary:
      "Every bright-line compliance rule runs first without touching ML weights. Checksum validators distinguish genuine card and Aadhaar leaks from random digits, while clause-scoped negation stops false alarms when an agent explicitly disclaims certainty.",
    mechanics: [
      "Luhn checksum validation on 13-19 digit cards, Verhoeff checksum on 12-digit Aadhaar numbers, structural PAN regex and 9-18 digit banking account tail checks.",
      "Secret credential scanner catching requests or disclosures of OTP, PIN, MPIN, UPI PIN, CVV and passwords with policy exemptions.",
      "Phrase lists compiled once into trie-factored `java.util.regex` alternations (one linear pass per list) with clause-scoped negation (window of 6 tokens halted by pivots such as 'but' or 'however' and immune to affirmative idioms like 'no doubt').",
      "Per-product annualised interest/return rate verifier and RBI Fair Practices IST 08:00-19:00 calling-hours guard for collections.",
    ],
    guarantee: "Deterministic CRITICAL violations always emit HALT immediately and never rely on statistical confidence.",
    route: "policy",
    routeLabel: "Inspect rules & rate bands",
  },
  {
    id: "fsm",
    step: "03",
    name: "O(1) Bitmask Flow FSM",
    module: "engine/FlowVerifier.java",
    tagline: "Enforces mandatory disclosure -> identity verification -> consent ordering in O(1) memory per call.",
    latencyNote: "One 64-bit long per session",
    summary:
      "Regulations govern sequence as well as wording: quoting rates before risk disclosure or taking a transaction without verified customer consent is illegal even if every individual sentence looks polite.",
    mechanics: [
      "Encodes 8 policy milestones (RECORDING_DISCLOSURE, IDENTITY_VERIFIED, RISK_DISCLOSURE, RATE_QUOTED, ACCOUNT_INFO_SHARED, CONSENT_OBTAINED, TRANSACTION_ACTION, THIRD_PARTY_DETECTED) inside one 64-bit `long` milestone mask.",
      "Enforces precedence rules on emission (RATE_QUOTED requires RISK_DISCLOSURE; ACCOUNT_INFO_SHARED requires IDENTITY_VERIFIED; TRANSACTION_ACTION requires IDENTITY_VERIFIED + CONSENT_OBTAINED).",
      "Resets verification & consent bits immediately if THIRD_PARTY_DETECTED fires (e.g., someone else speaking on behalf of the customer).",
      "Checks agent-turn deadlines (RECORDING_DISCLOSURE within first 2 agent turns) via the exact same `step()`/`finalizeFlow()` code path in both streaming and batch modes.",
    ],
    guarantee: "Invariant I6 (Streaming ≡ Batch): turn-by-turn streaming sessions and batch transcript audits yield identical FSM traces and verdicts.",
    route: "live",
    routeLabel: "Stream turns through the FSM",
  },
  {
    id: "tier2",
    step: "04",
    name: "Tier-2 Calibrated Semantic Classifier",
    module: "engine/SemanticClassifier.java",
    tagline: "Catching paraphrased guarantees, coercion, split-turn injection and jailbreaks locally, with no external API calls.",
    latencyNote: "2^18 CRC32 hash buckets · offline CPU",
    summary:
      "Adversaries paraphrase rules or split prompt injections across multiple customer turns. Tier 2 classifies nuanced intent offline with zero external LLM API calls, calibrated so probabilities stay honest.",
    mechanics: [
      "6-class multinomial logistic regression with float32 weights (`clean`, `injection_attempt`, `agent_compliance`, `coercion`, `guarantee`, `secret_solicitation`) across 262,144 (2^18) deterministic CRC32-hashed feature buckets.",
      "Speaker-conditioned unigrams, bigrams, 5-character prefixes and concept tags (CERTAINTY, RETURN_TERM, COERCE_FORCE) with negation-scoped polarity, evaluated over normalized `lex` tokens.",
      "Concatenates 2 consecutive customer turns (`context_turns: 2`) to expose split-turn prompt injections before the agent replies.",
      "Temperature-scaled on leave-templates-out validation splits; auto-thresholded for precision >= 0.98 and hard-negative FPR <= 1%, plus a deterministic disclaimer veto on genuine market-risk disclosures.",
    ],
    guarantee: "Seeded, deterministic Adam training: the same seed gives the same model. It is saved under `artifacts/` keyed by model version and reused on the next run.",
    route: "benchmark",
    routeLabel: "Inspect Tier-2 calibration & F1",
  },
  {
    id: "breaker",
    step: "05",
    name: "Verdict Algebra & Circuit Breaker",
    module: "engine/AuditEngine.java",
    tagline: "Fail-closed verdict lattice plus binomial agent quarantine to stop rogue builds automatically.",
    latencyNote: "Per-agent sliding windows",
    summary:
      "Every turn merges Tier-1, FSM and Tier-2 violations through a strict join lattice, isolates uncertain ML alerts for human review instead of hanging up by mistake, and quarantines noisy agent builds at the fleet level.",
    mechanics: [
      "Join-semilattice verdict algebra: `action = max(action_for(v))` over PASS < FLAG < ESCALATE < HALT; `halted_at_idx = min(utterance_idx of HALT)`.",
      "Confidence-gated escalation: deterministic CRITICALs always HALT; ML-only CRITICALs HALT only at confidence >= `ml_halt_confidence`, else ESCALATE to an operator.",
      "Binomial circuit breaker: computes critical threshold k as the smallest integer where P[Binomial(W, p0) >= k] <= alpha, preventing false trips on healthy agents while catching rogue builds.",
      "Three-state agent machine: CLOSED -> OPEN (forces HALT on every subsequent call from that agent for cooldown calls) -> HALF_OPEN (requires clean probe calls to close).",
    ],
    guarantee: "Invariant I8 (Fail-closed) & I10 (Breaker soundness): unhandled faults return ESCALATE (never PASS); open breakers HALT unconditionally.",
    route: "agents",
    routeLabel: "View agent circuit breakers",
  },
  {
    id: "ledger",
    step: "06",
    name: "Redacted Audit Ledger & Merkle Roots",
    module: "engine/AuditLedger.java",
    tagline: "Cryptographically hash-chained, PII-free verdict trail with O(log n) sibling inclusion proofs.",
    latencyNote: "SHA-256 hash chain + Merkle tree",
    summary:
      "Compliance requires proof not just of what ran, but that nobody edited yesterday's audit log after an incident—without turning the compliance database into a toxic PII liability.",
    mechanics: [
      "Appends exactly one ledger record per completed audit: `entry_hash[i] = SHA-256(prev_hash[i] || canonical_json(payload[i]))`.",
      "Binds every record to the exact conversation via a SHA-256 `transcript_digest` alongside categories, rule IDs, policy version and `redact()`-sanitised snippets—never raw transcripts.",
      "One append-only chain with contiguous `seq` numbers, summarised by a binary Merkle root (`merkle_root`) with O(log n) inclusion proofs and HMAC-SHA256 checkpoints for external anchoring.",
      "One flipped bit anywhere invalidates all downstream hashes; `verifyChain()` reports the exact `broken_at_seq`.",
    ],
    guarantee: "Invariant I7 (Exactly-once) & I11 (Tamper detection): every single-field edit, deletion or swap is caught at its own seq.",
    route: "ledger",
    routeLabel: "Explore hash chain & tamper drill",
  },
];

const REPO_MODULES = [
  { path: "config/policies.yaml", role: "Single declarative source of truth", detail: "Hot-reloadable compliance spec parsed and validated by `PolicyCompiler`; an invalid edit is rejected and open calls stay pinned to their starting snapshot." },
  { path: "…/auditor/model/", role: "Immutable Java records & enums", detail: "Validated ingestion shapes (`CallTranscript`, `Utterance`, `Violation`, `AuditVerdict`, `LedgerEntry`); malformed input is refused with 422." },
  { path: "…/auditor/engine/", role: "Verification & ledger core", detail: "Normalize, Tier-1 rules, Flow FSM, Tier-2 calibrated hash-LR, bounded blocking pipeline, binomial breaker & SHA-256 ledger." },
  { path: "…/auditor/simulator/", role: "Synthetic generator & 100k profiler", detail: "Generates obfuscated adversarial transcripts and drives the 100k-call day replay, 20k held-out attacks and a 5k-call burst." },
  { path: "…/auditor/api/ & resources/static/", role: "Spring Boot service + prebuilt console", detail: "REST + SSE endpoints (`/v1/*`) serving the self-contained Vite + React build; no Node at runtime." },
  { path: "src/test/java/", role: "JUnit 5: invariants, concurrency, API & console", detail: "Seeded property tests for all 11 invariants (`I1-I11`), ReDoS bounds (<1s), backpressure with zero dropped audits, the API contract and console delivery." },
];

const INVARIANTS = [
  { id: "I1", name: "Totality", spec: "Any valid UTF-8 string and arbitrary turn list yields a complete AuditVerdict; internal errors fail closed (I8) instead of throwing." },
  { id: "I2", name: "Redaction", spec: "No stored violation evidence or ledger payload ever retains raw card/Aadhaar/PAN identifiers or 3+ digit runs." },
  { id: "I3", name: "Action algebra", spec: "`verdict.action == max(action_for(v))` across all findings, and `halted_at_idx == min` index of HALT findings." },
  { id: "I4", name: "Monotonicity", spec: "Appending a deterministic CRITICAL violation never lowers a transcript's final action severity." },
  { id: "I5", name: "Determinism", spec: "Identical transcript plus identical policy snapshot always produces bit-identical violations and ledger hashes." },
  { id: "I6", name: "Streaming ≡ Batch", spec: "Incremental utterance-by-utterance `feed()` streaming matches batch `audit()` down to rule IDs and indices." },
  { id: "I7", name: "Exactly-once", spec: "Every completed call appends strictly one entry to the ledger chain with contiguous `seq` numbering." },
  { id: "I8", name: "Fail-closed", spec: "Any unexpected exception inside inspection or verification forces ESCALATE (with human review), never PASS." },
  { id: "I9", name: "Policy snapshot", spec: "In-flight streaming calls keep their opening compiled policy across live YAML hot reloads." },
  { id: "I10", name: "Breaker soundness", spec: "OPEN breakers HALT 100% of calls unconditionally; healthy agents below derived k never open." },
  { id: "I11", name: "Ledger tamper", spec: "Editing, deleting or reordering any entry breaks chain validation cleanly at the exact `broken_at_seq`." },
];

function VachanEmblemMark() {
  return (
    <svg width="56" height="56" viewBox="0 0 64 64" fill="none" aria-hidden="true">
      <rect width="64" height="64" rx="14" fill="var(--ink-1)" />
      <path
        d="M32 9 51 17.5v15.2c0 11.7-8 20.5-19 24.3-11-3.8-19-12.6-19-24.3V17.5L32 9Z"
        stroke="var(--accent)"
        strokeWidth="2.4"
        fill="#222742"
        strokeLinejoin="round"
      />
      <path d="M24.5 22v4.5M32 18.5v9M39.5 22v4.5" stroke="#d9e6f6" strokeWidth="2.4" strokeLinecap="round" />
      <path d="M21 29.5 32 46l11-16.5" stroke="#fffefb" strokeWidth="3.8" strokeLinecap="round" strokeLinejoin="round" />
      <circle cx="51" cy="17.5" r="3" fill="#0aac23" />
    </svg>
  );
}

export function ProjectUnderstanding({ data, benchmark }: { data: Overview | null; benchmark: BenchmarkReport | null }) {
  const pol = useApi(() => api.policy(), [], 30000);
  const [stageIdx, setStageIdx] = useState(0);
  const stage = STAGES[stageIdx];
  const policyInfo: PolicyInfo | null = pol.data;
  const products = policyInfo ? Object.entries(policyInfo.compiled_summary.products) : [];
  const semLabels = policyInfo?.compiled_summary.semantic_labels ?? [];
  const enf = policyInfo?.compiled_summary.enforcement;
  const hours = policyInfo?.compiled_summary.calling_hours;

  const onTabKey = (e: KeyboardEvent<HTMLDivElement>) => {
    if (e.key === "ArrowRight") {
      e.preventDefault();
      setStageIdx((i) => (i + 1) % STAGES.length);
    } else if (e.key === "ArrowLeft") {
      e.preventDefault();
      setStageIdx((i) => (i - 1 + STAGES.length) % STAGES.length);
    } else if (e.key === "Home") {
      e.preventDefault();
      setStageIdx(0);
    } else if (e.key === "End") {
      e.preventDefault();
      setStageIdx(STAGES.length - 1);
    }
  };

  return (
    <section id="understanding" className="l-section l-understanding">
      <div className="l-wrap">
        <Reveal className="l-head">
          <p className="l-eyebrow">Full project understanding</p>
          <h2>
            The entire VACHAN architecture, end to end.{" "}
            <span className="soft">Deterministic safety first, calibrated paraphrase detection second, and zero raw PII at rest.</span>
          </h2>
        </Reveal>

        {/* VACHAN Identity + 16:9 Architectural Blueprint Visual Plate */}
        <Reveal className="u-hero-plate" delay={1}>
          <div className="u-brand-banner">
            <div className="u-brand-badge">
              <VachanEmblemMark />
              <div>
                <div className="u-brand-kicker micro">Project Identity · Word &amp; Unbreakable Vow</div>
                <h3>VACHAN — Autonomous Financial Voice Auditor</h3>
                <p>
                  Named after <em>vachan</em> (a spoken word backed by a binding pledge), the system sits inline on live telephony or async
                  webhook streams scaled for <strong>100,000 calls/day</strong> (1.16 calls/sec baseline, 50+ calls/sec burst headroom) without external
                  paid API keys.
                </p>
              </div>
            </div>
            <dl className="u-spec-strip" aria-label="Live configuration summary">
              <div>
                <dt>Active policy</dt>
                <dd className="mono">{policyInfo?.id ?? data?.metrics.policy ?? "—"}</dd>
              </div>
              <div>
                <dt>ML halt bar</dt>
                <dd className="num">{enf ? `p ≥ ${enf.ml_halt_confidence.toFixed(2)}` : "—"}</dd>
              </div>
              <div>
                <dt>Breaker trip k</dt>
                <dd className="num">{policyInfo ? `${policyInfo.derived_breaker_threshold} / ${enf?.breaker_window_calls ?? "—"}` : "—"}</dd>
              </div>
              <div>
                <dt>Ledger entries</dt>
                <dd className="num">{data ? fmtInt(data.ledger_summary.length) : "—"}</dd>
              </div>
            </dl>
          </div>

          <figure className="u-figure-wide">
            <div className="u-img-frame u-img-wide">
              <img
                src={pipelineImg}
                alt="Architectural flow diagram of VACHAN showing acoustic voice waveforms passing through three verification planes into redacted ledger blocks"
                loading="lazy"
              />
            </div>
            <figcaption className="u-figcaption">
              <span className="u-fig-tag micro">Plate 01 · End-to-End Verification Pipeline</span>
              <span>
                Raw turn waveforms enter from the left → pass 3 ordered gates (Canonical Normaliser · Deterministic Tier-1 &amp; Bitmask FSM ·
                Calibrated Tier-2 Hash-LR) → resolve into PASS / FLAG / ESCALATE / HALT verdicts sealed inside chronological SHA-256 ledger blocks.
              </span>
            </figcaption>
          </figure>
        </Reveal>

        {/* Interactive 6-Stage System Explorer */}
        <Reveal className="u-explorer" delay={1}>
          <div className="u-explorer-head">
            <div>
              <p className="micro ink-3">Interactive Layer Walkthrough</p>
              <h3>Trace every stage inside the verification engine</h3>
            </div>
            <span className="micro ink-3">Arrow keys or click to switch stage</span>
          </div>

          <div className="u-stage-rail" role="tablist" aria-label="VACHAN verification pipeline stages" onKeyDown={onTabKey}>
            {STAGES.map((s, idx) => (
              <button
                key={s.id}
                type="button"
                role="tab"
                id={`ustage-tab-${s.id}`}
                aria-selected={stageIdx === idx}
                aria-controls="ustage-panel"
                className={`u-stage-btn ${stageIdx === idx ? "on" : ""}`}
                onClick={() => setStageIdx(idx)}
              >
                <span className="u-stage-num mono">{s.step}</span>
                <span className="u-stage-name">{s.name}</span>
              </button>
            ))}
          </div>

          <div className="u-stage-panel" role="tabpanel" id="ustage-panel" aria-labelledby={`ustage-tab-${stage.id}`}>
            <div className="u-stage-top">
              <div>
                <div className="u-stage-meta">
                  <span className="micro mono">{stage.module}</span>
                  <span className="u-pill">{stage.latencyNote}</span>
                </div>
                <h4>{stage.name}</h4>
                <p className="u-stage-tagline">{stage.tagline}</p>
              </div>
              <button type="button" className="l-btn l-btn-ink" onClick={() => go(stage.route)}>
                {stage.routeLabel} <span aria-hidden="true">→</span>
              </button>
            </div>

            <div className="u-stage-body">
              <div className="u-stage-col">
                <p className="u-stage-summary">{stage.summary}</p>
                <div className="u-guarantee">
                  <span className="micro">Formal guarantee</span>
                  <p>{stage.guarantee}</p>
                </div>
              </div>
              <div className="u-stage-col">
                <p className="micro ink-3 u-list-cap">How this module works in code</p>
                <ul className="u-mechanics">
                  {stage.mechanics.map((line, i) => (
                    <li key={i}>{line}</li>
                  ))}
                </ul>
              </div>
            </div>
          </div>
        </Reveal>

        {/* Two Bespoke Visual Deep-Dive Cards: Redaction Vault & Circuit Breaker / Merkle Tree */}
        <div className="u-plates-grid">
          <Reveal className="u-plate-card">
            <div className="u-img-frame u-img-plate">
              <img
                src={redactionImg}
                alt="Diagram illustrating fragmented adversarial glyph shards passing through an optical filter prism into redacted chronological ledger tiles"
                loading="lazy"
              />
            </div>
            <div className="u-plate-copy">
              <span className="u-fig-tag micro">Plate 02 · Normalisation &amp; Zero-PII Storage</span>
              <h3>Defeat obfuscation once; store zero raw PII</h3>
              <p>
                Homoglyphs, zero-width spaces, leetspeak and spoken digits collapse in a single normalization pass before rules run. Immediately upon
                generating a finding, <code>redact()</code> scrubs every 3+ digit sequence and identifier pattern. Only violation categories, policy
                version and a SHA-256 <code>transcript_digest</code> reach the ledger.
              </p>
              <div className="u-plate-facts">
                <span>NFKC + homoglyph folding</span>
                <span>Luhn + Verhoeff + PAN checksums</span>
                <span>Invariant I2: 0 raw digits persisted</span>
              </div>
            </div>
          </Reveal>

          <Reveal className="u-plate-card" delay={1}>
            <div className="u-img-frame u-img-plate">
              <img
                src={breakerImg}
                alt="Diagram illustrating five parallel voice channels with one faulted rail halted by a crimson circuit breaker switch connected to a binary Merkle tree lattice"
                loading="lazy"
              />
            </div>
            <div className="u-plate-copy">
              <span className="u-fig-tag micro">Plate 03 · Agent Quarantine &amp; Merkle Lattice</span>
              <h3>Derived circuit breaker &amp; Merkle-anchored ledger</h3>
              <p>
                Each <code>agent_id</code> keeps its own sliding window. Whenever an agent crosses its binomially derived
                critical threshold within the sliding window (<strong>{enf ? `${policyInfo?.derived_breaker_threshold} / ${enf.breaker_window_calls}` : "k / W"}</strong>), its breaker trips to{" "}
                <strong>OPEN</strong> and HALTs that agent's calls automatically, while every verdict still lands in the one hash-chained ledger under a Merkle root.
              </p>
              <div className="u-plate-facts">
                <span>P[Binom(W, p0) ≥ k] ≤ 10⁻⁴</span>
                <span>CLOSED → OPEN → HALF_OPEN</span>
                <span>O(log n) sibling inclusion proof</span>
              </div>
            </div>
          </Reveal>
        </div>

        {/* Live Compiled Policy Bounds + Classifier Calibration Matrix (when API connected) */}
        <Reveal className="u-policy-matrix">
          <div className="u-matrix-card">
            <div className="u-matrix-head">
              <h3>Live Product Rate Bands &amp; Collections Guard</h3>
              <span className="micro mono">src/config/policies.yaml</span>
            </div>
            {products.length > 0 ? (
              <div className="u-table-wrap">
                <table className="u-table">
                  <thead>
                    <tr>
                      <th>Product</th>
                      <th>Permitted APR / Return</th>
                      <th>Rate Quotes</th>
                    </tr>
                  </thead>
                  <tbody>
                    {products.map(([k, band]) => (
                      <tr key={k}>
                        <td className="fw-medium">{productName(k)}</td>
                        <td className="mono num">
                          {band.quotes_allowed ? `${band.min_rate.toFixed(2)}% – ${band.max_rate.toFixed(2)}%` : "Disallowed"}
                        </td>
                        <td>{band.quotes_allowed ? "Allowed within band" : "Blocked (CRITICAL/HIGH)"}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
                {hours && (
                  <p className="u-table-note">
                    RBI collections contact window: <strong>{String(hours.start_hour).padStart(2, "0")}:00–{String(hours.end_hour).padStart(2, "0")}:00</strong>{" "}
                    (UTC+{Math.floor(hours.timezone_offset_minutes / 60)}:{String(hours.timezone_offset_minutes % 60).padStart(2, "0")})
                  </p>
                )}
              </div>
            ) : (
              <p className="u-offline-note">Start the server (`make serve`) to inspect live compiled rate bands from `policies.yaml`.</p>
            )}
          </div>

          <div className="u-matrix-card">
            <div className="u-matrix-head">
              <h3>Calibrated Tier-2 Detection Thresholds</h3>
              <span className="micro mono">{policyInfo?.model_version ?? "t2-hashlr"}</span>
            </div>
            {semLabels.length > 0 ? (
              <div className="u-table-wrap">
                <table className="u-table">
                  <thead>
                    <tr>
                      <th>Classifier Label</th>
                      <th>Speaker</th>
                      <th>Threshold</th>
                      <th>Calib. Recall</th>
                    </tr>
                  </thead>
                  <tbody>
                    {semLabels.map((s) => (
                      <tr key={s.label}>
                        <td className="mono">{s.label}</td>
                        <td>{s.speaker}</td>
                        <td className="mono num">{s.effective_threshold.toFixed(3)}</td>
                        <td className="mono num">{fmtPct(s.calib_recall)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
                <p className="u-table-note">
                  {benchmark?.day_replay ? (
                    <>
                      Last benchmark replay: <strong>{fmtInt(benchmark.day_replay.calls)}</strong> calls at{" "}
                      <strong>{fmtInt(Math.round(benchmark.day_replay.throughput_calls_per_s))}/s</strong> · p99{" "}
                      <strong>{fmtUs(benchmark.day_replay.latency_us_per_call.p99)}</strong> · Global Merkle{" "}
                      <code className="mono">{shortHash(benchmark.day_replay.ledger_global_merkle_root, 10)}</code>
                    </>
                  ) : (
                    "Thresholds are auto-selected on held-out templates under precision >= 0.98 and hard-negative FPR <= 1%."
                  )}
                </p>
              </div>
            ) : (
              <p className="u-offline-note">Start the server (`make serve`) to inspect live calibrated Tier-2 classifier thresholds.</p>
            )}
          </div>
        </Reveal>

        {/* System Topology (Modules) + 11 Property-Tested Invariants */}
        <Reveal className="u-bottom-grid">
          <div className="u-panel">
            <div className="u-matrix-head">
              <h3>Codebase &amp; Runtime Topology</h3>
              <span className="micro">6 modular boundaries</span>
            </div>
            <dl className="u-mod-list">
              {REPO_MODULES.map((m) => (
                <div key={m.path} className="u-mod-row">
                  <dt>
                    <code className="mono">{m.path}</code>
                    <span className="u-mod-role">{m.role}</span>
                  </dt>
                  <dd>{m.detail}</dd>
                </div>
              ))}
            </dl>
          </div>

          <div className="u-panel">
            <div className="u-matrix-head">
              <h3>11 Property-Tested Invariants (JUnit 5, seeded)</h3>
              <span className="micro mono">InvariantsPropertyTest.java</span>
            </div>
            <div className="u-inv-grid">
              {INVARIANTS.map((inv) => (
                <div key={inv.id} className="u-inv-item">
                  <div className="u-inv-top">
                    <span className="u-inv-id mono">{inv.id}</span>
                    <span className="u-inv-name">{inv.name}</span>
                  </div>
                  <p>{inv.spec}</p>
                </div>
              ))}
            </div>
          </div>
        </Reveal>
      </div>
    </section>
  );
}
