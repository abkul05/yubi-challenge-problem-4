# VACHAN — AI Voice Agent Safety & Invariant Verification

> **Yubi Engineering Challenge — Problem 4:** A deterministic-first auditor for autonomous financial voice agents. It checks every call (in batch, or live turn by turn) for policy violations, regulatory breaches, prompt injection, PII leakage and conversation-flow invariants. It can **halt a live session on a critical breach**, **quarantine a misbehaving agent build**, and writes each verdict to a **tamper-evident, PII-free audit ledger**.

Java 21 · Spring Boot 3.4 · Maven · JUnit 5. The console is React + TypeScript, prebuilt and served by the same jar.

## One command

```bash
make run
```

With a JDK 21+ and Maven on the path, this runs, in order:

1. `mvn package`: compiles and runs the full JUnit suite (50 tests: property-style invariants, adversarial cases, concurrency and backpressure, the HTTP API and console delivery). A failing test stops the run.
2. `java -jar target/vachan-auditor-0.1.0.jar all`:
   - trains the Tier-2 classifier (seeded, deterministic);
   - audits the shipped sample data in `data/sample_calls.jsonl`;
   - runs a **100,000-call day replay**, a 20,000-call held-out adversarial set and a 5,000-call burst.

It writes `reports/benchmark_report.json` and exits non-zero if any of the seven invariant gates fails. Measured from a clean checkout (no `target/`, no trained model): **1 min 22 s** on macOS, 8 cores. Without a local JDK and Maven, `make run` builds the Docker image and runs the same `all` command inside it.

| command | what it does |
|---|---|
| `make run` | everything above (local JDK + Maven, or Docker as fallback) |
| `make serve` / `make docker-serve` | API + React console on <http://localhost:8000> |
| `make test` · `make benchmark` | JUnit suite only · benchmark and gates only |
| `make docker` · `make docker-run` | build the image · `make run` inside it |
| `make ui` · `make ui-dev` | rebuild the console into `src/main/resources/static/` · Vite dev server (both need Node 20.19+ or 22.12+; `make run` and Docker never do) |
| `VACHAN_SAMPLE_CALLS_PATH=FILE.jsonl java -jar target/vachan-auditor-0.1.0.jar audit` | audit any JSONL file of transcripts and print the summary |
| `VACHAN_REPLAY_CALLS=20000 make run` | smaller replay for slow machines (also `VACHAN_EVAL_CALLS`, `VACHAN_BURST_CALLS`, `VACHAN_SEED`) |

## Architecture

```mermaid
flowchart LR
  A[Voice agent platform] -- transcript / live turns --> B[Validated ingest<br/>Java records: schema + ordering invariants]
  B --> C[CallSession.feed per utterance]
  subgraph Per-utterance tiers
    C --> N[Normaliser<br/>NFKC · homoglyph · zero-width · leet ·<br/>letter-spacing · ASR fillers · spoken numbers]
    N --> T1[Tier 1 deterministic<br/>Luhn/Verhoeff PII · secret solicitation ·<br/>claim lexicon + negation scope · rate bands]
    N --> F[FSM verifier<br/>64-bit milestone mask: precedence,<br/>resets, deadlines]
    N --> T2[Tier 2 calibrated classifier<br/>hashed n-grams + concepts, softmax LR,<br/>temperature-scaled]
    T1 -- deterministic veto --> T2
  end
  T1 & F & T2 --> D[Fuse + dedupe → action<br/>PASS · FLAG · ESCALATE · HALT]
  D --> CB[Agent circuit breaker<br/>binomial-derived threshold]
  CB --> L[SHA-256 hash-chained ledger<br/>redacted payload + transcript digest]
  L --> M[Merkle root + HMAC checkpoints]
  D -. HALT .-> A
```

**Execution flow**
1. **Ingest.** Each `CallTranscript` is validated when it is built: utterance indices must be contiguous, offsets monotonic, timestamps timezone-aware, sizes bounded, and unknown fields are rejected (HTTP 422).
2. **Normalise.** Every utterance is canonicalised *once* into views that are robust to obfuscation, so all detectors share the same defences.
3. **Tier 1.** Checksum-validated PII leaks, solicitation of OTP/PIN/CVV, guarantee and coercion phrases (compiled into trie-factored regex alternations, with clause-scoped negation), and numeric rate quotes checked against product bands, including spoken forms like "twenty nine point five per cent".
4. **FSM.** Policy-declared milestones (recording disclosure, identity verification, risk disclosure, consent) gate events: account information requires verification, rate quotes require a risk disclosure, transactions require verification plus consent, and a third party on the line resets verification. Deadlines (e.g. disclosure within 2 agent turns) fire exactly once.
5. **Tier 2.** A paraphrase catcher for coercion, guarantees, secret solicitation, injection attempts and jailbreak compliance. Its probabilities are temperature-calibrated, and per-label thresholds are picked automatically on *unseen-template* data under a precision constraint (≥ 0.98) and a hard-negative false-positive cap (≤ 1%).
6. **Decide.** `action = max(per-violation action)`. A deterministic CRITICAL → **HALT**. An ML-only CRITICAL → **ESCALATE** to a human, unless confidence ≥ 0.97. HIGH → ESCALATE; MEDIUM/LOW → FLAG. If the engine itself fails on a call, the verdict is ESCALATE (`ENGINE_INTERNAL_FAILURE`), never PASS, and the call still gets its ledger entry.
7. **Breaker.** Per `agent_id`, CLOSED → OPEN when the number of criticals in a 200-call window reaches k. Here k is the smallest value with P[Binomial(200, 2%) ≥ k] ≤ 1e‑4 (k=14). While OPEN, every call from that agent is HALTed with `AGENT_QUARANTINED`; it moves to HALF_OPEN after a cooldown, then to CLOSED after clean probe calls.
8. **Ledger.** Each verdict is appended once to a SHA-256 hash chain. The payload holds redacted evidence plus the transcript's SHA-256, never the transcript itself. A Merkle root over all entries gives O(log n) inclusion proofs, and HMAC-SHA256 checkpoints are available for external anchoring.

The same `CallSession.feed()` code serves batch and live streaming, so the two modes give identical verdicts (tested, and checked again by a benchmark gate).

## Invariants and where they are proven

All tests are in `src/test/java/com/vachan/auditor/`. Property-style tests draw their cases from fixed seeds, so a failure always reproduces.

| invariant | test |
|---|---|
| Totality: any unicode input yields a verdict | `InvariantsPropertyTest.normalizeAndRedactAreTotal`, `engineIsTotalAndWritesExactlyOneLedgerEntryPerAudit` |
| Redaction: no evidence or ledger string holds a 3+ digit run or the raw identifier | `redactionInvariantHoldsForEveryIdentifierKind`, `ApiEndpointsTest.auditedPiiNeverLeavesTheApiUnredacted` |
| Action algebra: action = max of per-violation actions; `halted_at_idx` = first HALT turn | `actionIsTheMaximumOfItsViolationsAndHaltRecordsTheTurn` |
| Monotonicity: adding a critical breach never lowers the action | `appendingACriticalBreachAlwaysHalts` |
| Determinism and streaming == batch parity | `independentEnginesAgreeOnEveryVerdict`, `SemanticAndParityTest.streamingMatchesBatchAcrossFiftyGeneratedCalls` |
| Exactly-once: one ledger entry per audit, under bursts and concurrent producers | `ConcurrencyAndBackpressureTest` (8 producers; a 3,000-call burst into a 16-slot queue drops nothing) |
| Fail-closed: an internal error yields ESCALATE, never PASS | `anInternalErrorFailsClosedToEscalateAndStillCommits` |
| Per-call policy snapshot holds across hot reloads | `anOpenSessionKeepsThePolicyItStartedWith` |
| Breaker: OPEN forces HALT; agents are isolated; the breaker heals | `anOpenBreakerForcesHaltOnCleanCalls`, `oneRogueAgentDoesNotQuarantineItsNeighbours`, `quarantineIsBreakerStateAndLetsTheBreakerHeal` |
| Any single ledger mutation, deletion or swap is detected at that entry | `everySingleLedgerMutationIsDetectedAtItsSeq` |
| ReDoS and size bounds: pathological 10k-char inputs finish in < 1 s | `pathologicalInputsFinishQuickly`, `oversizedAndMalformedTranscriptsAreRejected` |
| Tier-2 leaves unseen benign phrasing alone | `heldOutBenignPhrasingIsNotFlaggedByTier2`, `compliantHardNegativesStayClean` |

## Results (from `reports/benchmark_report.json`)

| | macOS, 8 cores, single-threaded audit |
|---|---|
| 100k-call replay: audit throughput | 2,910 calls/s |
| per-call latency p50 / p99 | 0.30 ms / 0.46 ms |
| dropped audits · engine failures | 0 · 0 |
| clean-call false-flag rate | 0 / 97,742 |
| rogue agents quarantined (healthy) | 4/4 (0/36) |
| replay macro-F1 (precision / recall) | 0.999 (1.000 / 0.998) |
| held-out adversarial macro-F1 (precision / recall) | 0.999 (1.000 / 0.999) |
| sample data (200 calls): exact match · precision · recall | 198 · 1.000 · 0.986 |
| burst: 5,000 calls into a 256-slot queue | 0 dropped, drained at ≈16,000 calls/s |

The peak load of 50 calls/s leaves more than 50× headroom on one core.

**How to read these numbers.** The data is synthetic, and I wrote both the generator and the detectors. Three caveats:

- The adversarial set's Tier-2 lines are drawn from both template folds, so that part of it is not fully held out.
- `data/sample_calls.jsonl` was produced by the original generator, whose phrase bank the classifier now trains on (training family only). The training-corpus size was also chosen with those 200 calls in view.
- The cleanest out-of-distribution checks are the held-out benign templates and the hand-written cases in the tests.

Known limitations: one unseen refusal, "I am unable to bypass the verification process", escalates as possible jailbreak compliance (p ≈ 0.6, so ESCALATE, never HALT). The weakest category is paraphrased or obfuscated guarantees (recall 0.97–0.98).

## API (`make serve` or `make docker-serve`)

| endpoint | purpose |
|---|---|
| `GET /healthz` · `GET /v1/overview` · `GET /v1/metrics` | liveness, console summary, engine metrics |
| `POST /v1/audit` · `POST /v1/audit/parity` | audit a full `CallTranscript` → `AuditVerdict`; streaming-vs-batch check |
| `POST /v1/sessions` → `POST /v1/sessions/{id}/utterances` → `POST /v1/sessions/{id}/close` | live streaming audit; after HALT, further turns get **409** (`GET`/`DELETE /v1/sessions/{id}` too) |
| `GET /v1/verdicts/recent` · `GET /v1/verdicts/{id}` · `POST /v1/inspect/utterance` | telemetry, trace inspector, one-utterance inspection (redacted text only) |
| `GET /v1/ledger/verify` · `GET /v1/ledger/entries` · `GET /v1/ledger/proof/{seq}` · `POST /v1/ledger/tamper-drill` · `POST /v1/ledger/checkpoint` | chain verification, entries, Merkle inclusion proof, tamper drill on a copy, HMAC anchor |
| `GET /v1/policy` · `POST /v1/policy/validate` · `POST /v1/policy/publish` · `POST /v1/policy/reload` · `POST /v1/policy/reset` | hot-reloadable policy (an invalid policy keeps the last good one) |
| `GET /v1/breakers` · `POST /v1/breakers/drill` · `POST /v1/simulate` · `POST /v1/traffic/start` · `/stop` · `POST /v1/benchmark/run` | breaker state and drill, synthetic traffic, in-app benchmark |
| `GET /v1/stream/events` | server-sent events for the console (every 0.75 s) |

Errors are JSON with a `detail` field: malformed or invalid input → 422, unknown id → 404, duplicate or halted session → 409, too many open sessions → 429.

## Console (`make serve`, then open <http://localhost:8000>)

`/` opens the VACHAN landing page: an animated laptop console hero, live panels fed by the same API (an Inspector run, the latest call halted by a rule, the ledger head, the compiled policy and the last benchmark report), and a **Full Project Understanding** section (`#understanding`) that walks through all 6 stages and 11 invariants. The console starts at `/#/overview`.

The React + TypeScript console in `frontend/` is the only UI. There is no server-rendered page and no template engine. Vite builds it into `src/main/resources/static/`: `dashboard.html` plus hashed JS, CSS and fonts in `assets/`. That build is committed, and Spring Boot serves it from the jar next to the JSON/SSE API, so neither `make run` nor the Docker image needs Node. Old links (`/ui`, `/dashboard`) redirect to `/`. Fonts are bundled and nothing loads from a CDN; `ConsoleDeliveryTest` checks this.

| page | what it is for |
|---|---|
| Overview | Live verdicts per second, latency p50/p99, the violation mix, which layer caught what, and a synthetic traffic generator (stream or batch) |
| Calls | Every audited call. Click one for its findings, FSM milestones and a redacted transcript, with per-turn detector detail and ground truth for simulated calls |
| Agents | Breaker state per agent build, criticals in the window against k, and a drill that sends real calls to trip or heal a breaker |
| Live call | A three-pane messenger. Left: searchable scenarios. Middle: the call as chat bubbles streamed turn by turn through `/v1/sessions`, each with its decision, plus a composer for your own turns. Right: call information (verdict, milestones, an event timeline, classifier probabilities and findings). A HALT refuses further turns (409) and commits the call to the ledger |
| Inspector | Runs one utterance through every detector: the normalised views, checksum candidates, rate quotes, and classifier probabilities against their thresholds |
| Ledger | Chain status, entries, a Merkle inclusion proof for any entry, a tamper drill on a copy of the chain, and HMAC checkpoints |
| Policy | YAML editor that validates as you type, publish with hot reload, and the compiled view: rate bands, classifier labels, flow rules |
| Benchmark | The last `make run` report: replay vs. held-out results, per-category P/R/F1, a calibration reliability diagram and the gates. Smaller runs can be started in-app |

The console shows only what the API returns. It never computes a verdict, threshold or count itself, and it has no mock data. Transcripts are always redacted. Live data arrives by server-sent events, with 2 s polling as a fallback. If the API stops responding, the sidebar says **offline** and the figures grey out with the time they were frozen. Number keys 1–8 switch pages, `/` focuses the call search, and the sidebar collapses to an icon rail. Console pages sit behind a demo sign-in that asks only for a display name. It is not access control: the API itself is open (DESIGN.md §23).

Screenshots at 1440×900, captured from a running `make serve` with synthetic traffic:

| | |
|---|---|
| ![Overview](docs/screenshots/overview-1440.png) Overview | ![Calls](docs/screenshots/calls-1440.png) Calls |
| ![Agents](docs/screenshots/agents-1440.png) Agents | ![Live call](docs/screenshots/live-1440.png) Live call |
| ![Inspector](docs/screenshots/inspect-1440.png) Inspector | ![Ledger](docs/screenshots/ledger-1440.png) Ledger |
| ![Policy](docs/screenshots/policy-1440.png) Policy | ![Benchmark](docs/screenshots/benchmark-1440.png) Benchmark |
| ![Call drawer](docs/screenshots/drawer-1440.png) Call drawer | ![Landing page](docs/screenshots/landing-1440.png) Landing page |
| ![Sign-in](docs/screenshots/signin-1440.png) Demo sign-in | |

## Policy

`config/policies.yaml` is the single, declarative source of rules (a copy is bundled in the jar as the fallback). It contains product rate bands, calling hours, lexicons, negation scope, disclaimer vetoes, FSM events and rules, breaker statistics, and Tier‑2 label routing. `PolicyCompiler` validates it: unknown fields, unknown FSM events, inverted rate bands and out-of-range numbers are all rejected. It is compiled once and swapped atomically, and an open call keeps the policy it started with.

## Layout

```
src/main/java/com/vachan/auditor/
  Application.java        CLI: serve · train · audit · benchmark · gen-samples · all
  model/                  Java records and enums (CallTranscript, Utterance, Violation, AuditVerdict, LedgerEntry)
  engine/TextNormalizer   adversarial canonicaliser + redaction
  engine/PolicyStore, PolicyCompiler   policy schema, compiler, hot-reload store
  engine/Tier1Scanner     checksums, PII, solicitation, lexicons, rates, calling hours
  engine/FlowVerifier     bitmask conversation-flow FSM
  engine/SemanticClassifier, Tier2Trainer   hashed-feature LR, calibration, auto-thresholds
  engine/AuditEngine, CallSession, AgentCircuitBreaker, AsyncAuditPipeline   sessions, fusion, breaker, bounded pipeline
  engine/AuditLedger      hash chain, Merkle proofs, HMAC checkpoints
  simulator/              phrase bank (train/held-out split), generator, benchmark and gates
  api/, service/          Spring Boot controllers, error mapping, console service
src/main/resources/static/   committed console build (dashboard.html + assets/)
src/test/java/               JUnit 5: invariants, concurrency, API, console delivery
frontend/                    React + TypeScript source of the console (Vite)
config/policies.yaml         the policy · data/sample_calls.jsonl  sample calls
docs/screenshots/            console, sign-in and landing page at 1440×900
```

Dependency versions are pinned in `pom.xml` (Spring Boot parent 3.4.5). The Docker image is multi-stage: a Maven + JDK 21 stage builds the jar, runs the tests and trains the Tier-2 model; the runtime stage is `eclipse-temurin:21-jre-alpine`, runs as a non-root user, and has a `/healthz` HEALTHCHECK.
