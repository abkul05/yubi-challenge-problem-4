**Submission Header:** Problem 4 – AI Voice Agent Safety & Invariant Verification


**Candidate Name:** Aditya Bipin Kulkarni

**Institution & Roll Identifier:** Vellore Institute of Technology| 23BSA10171


**GitHub Repository Link:** https://github.com/abkul05/yubi-challenge-problem-4


**Target Commit Hash:** 77205a5fbc630030159b01156cc10cd79d46e9f7





## 1. Problem Definition
Voice agents handle 100k financial calls/day (1.16 cps average, 50+ cps peaks). Every call must be audited against hard rules: no PII leakage, no OTP/PIN/CVV solicitation, no guaranteed or out-of-band rate claims, no coercive collections, disclosure → verification → consent ordering, and RBI calling hours. The audit must resist paraphrase, obfuscation and prompt injection, be tamper-evident, and stop live calls.

## 2. Solution Approach with Use Case
1. The platform posts a transcript, or streams turns to `/v1/sessions/{id}/utterances`.
2. Each turn is canonicalised, then checked by deterministic rules, a flow FSM and a calibrated classifier.
3. The verdict is PASS, FLAG, ESCALATE or **HALT**. A halted session rejects further turns (409).
4. Repeat offenders are quarantined; verdicts go to a hash-chained, PII-free ledger.

**Trade-off:** deterministic first (auditable, fast); ML adds paraphrase recall. ML-only criticals *escalate* rather than hang up: a false halt costs a customer call.

## 3. User Interface
React console, the only UI, prebuilt into the Spring Boot jar, so `make run`/Docker never need Node. It shows redacted API data only, with an explicit offline state: telemetry, a messenger-style live call, traces, inspector, breaker drills, Merkle ledger, policy hot reload, benchmarks.

## 4. System Architecture & Technical Approach
Java 21 and Spring Boot 3.4, shipped as one jar.
- **Normaliser:** NFKC, homoglyphs, zero-width, leetspeak, letter-spacing, ASR fillers, spoken numbers ("twenty nine point five per cent" → 29.5).
- **Tier 1:** Luhn- and Verhoeff-validated identifiers; phrase lists compiled into trie-factored regexes with clause-scoped negation; rate quotes parsed and checked against product bands.
- **FSM:** a 64-bit mask over policy-declared milestones with precedence, reset and deadline rules; O(1) memory per session.
- **Tier 2:** hashed, speaker-conditioned n-grams plus concept features feeding a softmax regression. Calibration is leave-templates-out. Thresholds are auto-selected under precision ≥ 0.98 and hard-negative FPR ≤ 1%.
- **Breaker:** threshold k is the smallest value with P[Binomial(200, 2%) ≥ k] ≤ 1e-4.
- **Runtime:** a bounded blocking queue (full means producers wait; nothing drops). Internal errors fail closed to ESCALATE.

## 5. Invariants, Concurrency & Edge Conditions
Proven with seeded JUnit property tests: totality on arbitrary unicode; redaction (no 3+ digit run is ever persisted); action = max over violations; monotonicity; determinism and streaming ≡ batch; exactly one ledger entry per audit under bursts and concurrent producers; fail-closed behaviour; per-call policy snapshots across hot reloads; breaker soundness; detection of any ledger mutation.

Adversarial tests cover obfuscated PII, split-turn injection, ReDoS-shaped inputs (< 1 s), replayed turns and interleaved sessions.

## 6. Empirical Benchmarks
Environment: macOS, 8 cores, seed 2026; full numbers in `reports/benchmark_report.json`.
- **100k-call replay:** 2.9k calls/s on one thread, p50 0.30 ms, p99 0.46 ms. 0 dropped audits, 0 engine failures. **0 false flags on 97,742 clean calls.** The breaker caught 4/4 rogue agents and 0/36 healthy ones.
- **Held-out set, 50% obfuscated (20k calls):** macro-F1 0.999 at precision 1.000, recall 0.999; guarantees are weakest (0.985).
- **Sample data (200 calls):** 198 exact, precision 1.000, recall 0.986.
- **Burst:** 5,000 calls into a 256-slot queue, 0 dropped. `make run` takes 82 s from a clean checkout.

Caveat: synthetic data, generator and detectors share an author, the adversarial set's Tier-2 lines span both template folds, and corpus size was tuned with the sample data in view.

## 7. Trade-Off Analysis & Scalability Limits
- **Linear model vs transformer:** ~1000× cheaper and deterministic, but paraphrase recall is weaker.
- **One hash chain vs shards:** totally ordered and simple, but appends serialise on one lock.
- **Single-threaded audit:** >50× headroom over the 50 cps peak.

At 10× load the single ledger writer and in-memory state bottleneck first. Remediation: `agent_id`-partitioned Kafka, stateless workers, a WORM ledger with HMAC/Merkle anchors, and Tier 2 distilled from an offline LLM judge.

## 8. AI Assistance Audit Log
**Tools:** Claude Code (Claude Opus 5.5); every change was reviewed and benchmarked.

**Flaws the AI introduced, and their fixes:**
1. **Calibration on training templates.** The temperature hit the grid floor and ECE showed ≈ 0; fixed with leave-templates-out calibration.
2. **Base-rate blindness.** Class-balanced thresholds produced 212 clean-call false alarms; fixed with a hard-negative FPR cap.
3. **Guessed breaker threshold.** It quarantined 127 of 384 healthy agents; replaced with the binomial-derived k.
4. **Python → Java port regressions**, caught by new property tests: breaker quarantine and fail-closed handling vanished; `dropped_audits` was hard-coded to 0; a repeated regex group overflowed the stack on long input; the Tier-2 corpus shrank, so greetings were flagged as guarantees. Each is fixed and regression-tested.
5. **A burst gate that could not fail:** the queue was sized to the burst; now 256 slots with blocking backpressure.
