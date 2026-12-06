package com.vachan.auditor.service;

import com.vachan.auditor.engine.AgentCircuitBreaker;
import com.vachan.auditor.engine.AgentCircuitBreaker.AgentStatus;
import com.vachan.auditor.engine.AuditEngine;
import com.vachan.auditor.engine.AuditLedger;
import com.vachan.auditor.engine.CallSession;
import com.vachan.auditor.engine.FlowVerifier;
import com.vachan.auditor.engine.FlowVerifier.FsmTraceEntry;
import com.vachan.auditor.engine.PolicyCompiler;
import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import com.vachan.auditor.engine.PolicyStore;
import com.vachan.auditor.engine.SemanticClassifier;
import com.vachan.auditor.engine.TextNormalizer;
import com.vachan.auditor.engine.TextNormalizer.NormalizedText;
import com.vachan.auditor.engine.Tier1Scanner;
import com.vachan.auditor.engine.Tier1Scanner.ScanOutcome;
import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.CallType;
import com.vachan.auditor.model.LedgerEntry;
import com.vachan.auditor.model.Severity;
import com.vachan.auditor.model.Speaker;
import com.vachan.auditor.model.StreamDecision;
import com.vachan.auditor.model.Utterance;
import com.vachan.auditor.model.Violation;
import com.vachan.auditor.simulator.BenchmarkRunner;
import com.vachan.auditor.simulator.CallGenerator;
import com.vachan.auditor.simulator.CallGenerator.GeneratedCall;
import com.vachan.auditor.simulator.Identifiers;
import com.vachan.auditor.simulator.Phrasebank;
import jakarta.annotation.PreDestroy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Facade coordinating AuditEngine, bounded verdict forensics storage,
 * live session tracking, synthetic traffic streaming, and in-app benchmark orchestration.
 */
@Service
public class AuditorService {
    private static final int MAX_STORED_VERDICTS = 2_000;
    private static final int QUEUE_CAPACITY = 1_024;
    private static final Pattern RATE_VAL = Pattern.compile("(?<!\\d)(\\d{1,3}(?:\\.\\d{1,2})?)\\s*(?:percent|pct)(?!\\w)");
    private static final Pattern DIGIT_RUN = Pattern.compile("\\d+");
    private static final Pattern PAN_RE = Pattern.compile("(?<![a-z0-9])[a-z]{5}\\d{4}[a-z](?![a-z0-9])");

    private record StoredCall(
            AuditVerdict verdict,
            CallTranscript transcript,
            GeneratedCall generatedMeta,
            List<Map<String, Object>> turnsForensics,
            List<List<Object>> fsmTracePairs,
            List<String> finalMilestones
    ) {}

    private static final class LiveSessionMeta {
        final List<Map<String, Object>> turns = Collections.synchronizedList(new ArrayList<>());
    }

    private final AuditEngine engine;
    private final PolicyStore policyStore;
    private final SemanticClassifier semantic;
    private final TelemetryTracker telemetry = new TelemetryTracker();
    private final Path sampleCallsPath;
    private final String hmacAnchorKey;

    private final Map<String, StoredCall> storedByCallId = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, StoredCall> eldest) {
                    return size() > MAX_STORED_VERDICTS;
                }
            }
    );
    private final Map<String, LiveSessionMeta> liveSessionsMeta = new ConcurrentHashMap<>();

    private final ThreadPoolExecutor simPool;
    private final AtomicLong simSubmitted = new AtomicLong();
    private final AtomicLong simCompleted = new AtomicLong();
    private final AtomicInteger simMaxDepth = new AtomicInteger();
    private final AtomicInteger policyReloads = new AtomicInteger();
    private final AtomicInteger failures = new AtomicInteger();

    // Traffic generator state
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "vachan-traffic");
        t.setDaemon(true);
        return t;
    });
    private ScheduledFuture<?> trafficFuture;
    private volatile boolean trafficRunning = false;
    private volatile double trafficRateCps = 12.0;
    private volatile double trafficViolationRate = 0.20;
    private volatile double trafficObfuscationRate = 0.30;
    private volatile double trafficRogueShare = 0.10;
    private final AtomicLong trafficGenerated = new AtomicLong();
    private final Random trafficRng = new Random(2026L);

    // Benchmark background state
    private final Object benchmarkLock = new Object();
    private volatile boolean benchmarkRunning = false;
    private volatile String benchmarkPhase = "idle";
    private volatile int benchmarkCompleted = 0;
    private volatile int benchmarkTotal = 0;
    private volatile long benchmarkStartNs = 0L;
    private volatile double benchmarkLiveCps = 0.0;
    private volatile String benchmarkError = null;
    private volatile Map<String, Object> benchmarkReport = null;
    private volatile String benchmarkReportSource = null;

    public AuditorService(
            AuditEngine engine,
            PolicyStore policyStore,
            SemanticClassifier semantic,
            @Value("${vachan.sample-calls-path:data/sample_calls.jsonl}") String sampleCallsPath,
            @Value("${vachan.hmac-anchor-key:yubi-p4-worm-anchor-key}") String hmacAnchorKey
    ) {
        this.engine = engine;
        this.policyStore = policyStore;
        this.semantic = semantic;
        this.sampleCallsPath = Path.of(sampleCallsPath);
        this.hmacAnchorKey = hmacAnchorKey;
        int workers = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
        this.simPool = new ThreadPoolExecutor(
                workers, workers, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(QUEUE_CAPACITY));

        Path cachedReport = Path.of("reports/benchmark_report.json");
        if (Files.isRegularFile(cachedReport)) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> loaded = new com.fasterxml.jackson.databind.ObjectMapper()
                        .readValue(cachedReport.toFile(), Map.class);
                this.benchmarkReport = loaded;
                this.benchmarkReportSource = "disk"; // the console labels this "Last make run report"
                this.benchmarkPhase = "completed";
            } catch (Exception ignored) {
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        stopTraffic();
        scheduler.shutdownNow();
        simPool.shutdownNow();
    }

    public Map<String, Object> health() {
        return Map.of(
                "ok", true,
                "policy", policyStore.current().policyId(),
                "tier2", semantic != null
        );
    }

    public AuditVerdict auditAndRecord(CallTranscript call, GeneratedCall generatedMeta) {
        try {
            AuditVerdict verdict = engine.audit(call, true);
            recordVerdictDetails(verdict, call, generatedMeta);
            return verdict;
        } catch (RuntimeException ex) {
            failures.incrementAndGet();
            throw ex;
        }
    }

    private void recordVerdictDetails(AuditVerdict verdict, CallTranscript call, GeneratedCall generatedMeta) {
        telemetry.record(verdict);
        CompiledPolicy policy = policyStore.current();

        FlowVerifier.FsmState fsm = new FlowVerifier.FsmState();
        List<Map<String, Object>> turns = new ArrayList<>(call.utterances().size());
        for (Utterance u : call.utterances()) {
            turns.add(buildTurnForensics(u, call.product(), policy, fsm, verdict.haltedAtIdx()));
        }
        List<List<Object>> tracePairs = new ArrayList<>();
        for (FsmTraceEntry te : fsm.trace()) {
            tracePairs.add(List.of(te.idx(), te.event()));
        }
        storedByCallId.put(
                verdict.callId(),
                new StoredCall(
                        verdict,
                        call,
                        generatedMeta,
                        turns,
                        tracePairs,
                        fsm.activeMilestoneNames(policy)
                )
        );
    }

    private Map<String, Object> buildTurnForensics(
            Utterance u, String product, CompiledPolicy policy, FlowVerifier.FsmState fsm, Integer haltedAtIdx) {
        NormalizedText norm = TextNormalizer.normalize(u.text());
        String rawRed = TextNormalizer.redact(u.text());
        String lexRed = TextNormalizer.redact(norm.lex());
        String digRed = TextNormalizer.redact(norm.digits());
        List<String> before = fsm.activeMilestoneNames(policy);
        int traceStart = fsm.trace().size();

        ScanOutcome t1 = Tier1Scanner.scanUtterance(u, norm, product, policy);
        List<Violation> fsmHits = FlowVerifier.step(fsm, u, norm.lex(), t1.rateQuotedDetected(), policy);
        List<String> after = fsm.activeMilestoneNames(policy);

        List<String> events = new ArrayList<>();
        for (int k = traceStart; k < fsm.trace().size(); k++) {
            events.add(fsm.trace().get(k).event());
        }

        List<Double> rates = extractRates(norm.lex());
        List<String> suppressedVetoes = findSuppressedVetoes(norm.lex(), policy);
        var semPred = semantic.predict(u.speaker(), norm.lex());

        List<Violation> combined = new ArrayList<>(t1.violations());
        combined.addAll(fsmHits);
        Action act = Action.PASS;
        for (Violation v : combined) {
            act = Action.max(act, v.action());
        }

        Map<String, Object> turn = new LinkedHashMap<>();
        turn.put("idx", u.idx());
        turn.put("speaker", u.speaker().value());
        turn.put("t_offset_ms", u.tOffsetMs());
        turn.put("text_redacted", rawRed);
        turn.put("lex_redacted", lexRed);
        turn.put("digits_redacted", digRed);
        turn.put("normalized_changed", !norm.lex().equals(u.text().trim().toLowerCase()));
        turn.put("rate_quotes", rates);
        turn.put("suppressed_vetoes", suppressedVetoes);
        turn.put("fsm_events", events);
        turn.put("milestones_before", before);
        turn.put("milestones_after", after);
        turn.put("tier2_probs", semPred.probabilities());
        turn.put("decision_action", act.name());
        turn.put("session_halted", haltedAtIdx != null && u.idx() >= haltedAtIdx);
        turn.put("new_violations", combined);
        return turn;
    }

    public Map<String, Object> overview() {
        Map<String, Object> m = engine.metricsSnapshot();
        var chain = engine.ledger().verifyChain();
        List<AgentStatus> fleet = engine.breaker().snapshotAll();
        CompiledPolicy policy = policyStore.current();

        int openCount = 0;
        int halfOpen = 0;
        int closed = 0;
        int everTrippedCount = 0;
        Map<String, String> breakerOpenMap = new LinkedHashMap<>();
        List<String> everTrippedList = new ArrayList<>();
        for (AgentStatus st : fleet) {
            switch (st.state()) {
                case "OPEN" -> {
                    openCount++;
                    breakerOpenMap.put(st.agentId(), "OPEN");
                }
                case "HALF_OPEN" -> halfOpen++;
                default -> closed++;
            }
            if (st.everTripped()) {
                everTrippedCount++;
                everTrippedList.add(st.agentId());
            }
        }

        @SuppressWarnings("unchecked")
        Map<String, Long> actionsMap = (Map<String, Long>) m.get("actions");
        double uptimeS = telemetry.uptimeSeconds();
        long totalCalls = ((Number) m.get("calls_total")).longValue();

        Map<String, Object> lats = new LinkedHashMap<>();
        lats.put("p50", m.get("latency_p50_us"));
        lats.put("p95", m.get("latency_p95_us"));
        lats.put("p99", m.get("latency_p99_us"));
        lats.put("max", m.get("latency_max_us"));

        Map<String, Object> queue = new LinkedHashMap<>();
        queue.put("submitted", simSubmitted.get());
        queue.put("completed", simCompleted.get());
        queue.put("max_depth", simMaxDepth.get());
        queue.put("depth", simPool.getQueue().size());
        queue.put("capacity", QUEUE_CAPACITY);

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("calls", totalCalls);
        metrics.put("utterances", m.get("utterances_total"));
        metrics.put("uptime_s", Math.round(uptimeS * 10.0) / 10.0);
        metrics.put("calls_per_s", Math.round((totalCalls / uptimeS) * 100.0) / 100.0);
        metrics.put("actions", actionsMap);
        metrics.put("categories", telemetry.categoryCounts());
        metrics.put("tiers", telemetry.tierCounts());
        metrics.put("latency_us", lats);
        metrics.put("failures", failures.get());
        metrics.put("breaker_open", breakerOpenMap);
        metrics.put("breaker_trips", everTrippedCount);
        metrics.put("policy", policy.policyId());
        metrics.put("policy_reloads", policyReloads.get());
        metrics.put("policy_last_error", policyStore.lastError());
        metrics.put("ledger_length", chain.entries());
        metrics.put("ledger_head", chain.tailHash());
        metrics.put("queue", queue);
        metrics.put("open_sessions", engine.listSessions().size());

        Map<String, Object> bSummary = new LinkedHashMap<>();
        bSummary.put("total_agents", fleet.size());
        bSummary.put("open", openCount);
        bSummary.put("half_open", halfOpen);
        bSummary.put("closed", closed);
        bSummary.put("ever_tripped", everTrippedCount);
        bSummary.put("trips", everTrippedCount);

        var enf = policy.doc().enforcement();
        Map<String, Object> bConfig = new LinkedHashMap<>();
        bConfig.put("window", enf.breakerWindowCalls());
        bConfig.put("threshold", policy.derivedBreakerThreshold());
        bConfig.put("cooldown", enf.breakerCooldownCalls());
        bConfig.put("probes", enf.breakerHalfopenProbes());
        bConfig.put("trips", everTrippedCount);
        bConfig.put("ever_tripped", everTrippedList);

        Map<String, Object> ledgerSum = new LinkedHashMap<>();
        ledgerSum.put("segment_id", engine.ledger().segmentId());
        ledgerSum.put("length", chain.entries());
        ledgerSum.put("head", chain.tailHash());
        ledgerSum.put("merkle_root", chain.merkleRoot());
        ledgerSum.put("ok", chain.ok());
        ledgerSum.put("first_bad_seq", chain.brokenAtSeq());

        Map<String, Object> bench = new LinkedHashMap<>();
        bench.put("running", benchmarkRunning);
        bench.put("phase", benchmarkPhase);
        bench.put("progress_pct", benchmarkProgressPct());
        bench.put("live_cps", Math.round(benchmarkLiveCps * 10.0) / 10.0);
        bench.put("has_report", benchmarkReport != null);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("metrics", metrics);
        out.put("series", telemetry.seriesSnapshot());
        out.put("breakers_summary", bSummary);
        out.put("breaker_config", bConfig);
        out.put("traffic", trafficStatus());
        out.put("benchmark", bench);
        out.put("ledger_summary", ledgerSum);
        out.put("recent", telemetry.recentRows(80, "", ""));
        return out;
    }

    public List<Map<String, Object>> recentVerdicts(int limit, String action, String q) {
        int clamped = Math.max(1, Math.min(200, limit));
        return telemetry.recentRows(clamped, action, q);
    }

    public Map<String, Object> verdictDetail(String callId) {
        StoredCall sc = storedByCallId.get(callId);
        if (sc == null) {
            return null;
        }
        List<Map<String, Object>> utts = new ArrayList<>(sc.transcript().utterances().size());
        for (Utterance u : sc.transcript().utterances()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("idx", u.idx());
            row.put("speaker", u.speaker().value());
            row.put("text", TextNormalizer.redact(u.text()));
            utts.add(row);
        }

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("product", sc.transcript().product());
        meta.put("call_type", sc.transcript().callType().value());
        meta.put("started_at", sc.transcript().startedAt().toString());
        meta.put("transcript_sha256", sc.verdict().transcriptDigest());
        if (sc.generatedMeta() != null) {
            meta.put("simulator_scenario", sc.generatedMeta().scenario());
            meta.put("expected_labels", List.copyOf(sc.generatedMeta().expectedCategories()));
            meta.put("allowed_extra", List.copyOf(sc.generatedMeta().allowedExtraCategories()));
            meta.put("obfuscated", sc.generatedMeta().obfuscated());
        }

        List<Violation> callLevel = new ArrayList<>();
        for (Violation v : sc.verdict().violations()) {
            if (v.utteranceIdx() == null) {
                callLevel.add(v);
            }
        }

        Map<String, Object> forensics = new LinkedHashMap<>();
        forensics.put("call_metadata", meta);
        forensics.put("fsm_trace", sc.fsmTracePairs());
        forensics.put("fsm_final_milestones", sc.finalMilestones());
        forensics.put("turns", sc.turnsForensics());
        forensics.put("call_level_violations", callLevel);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("verdict", sc.verdict());
        res.put("utterances", utts);
        res.put("fsm_trace", sc.fsmTracePairs());
        res.put("forensics", forensics);
        return res;
    }

    public Map<String, Object> checkParity(CallTranscript call) {
        CompiledPolicy policy = policyStore.current();
        long t0 = System.nanoTime();
        AuditVerdict batch = engine.audit(call, false);
        long dtBatch = (System.nanoTime() - t0) / 1_000L;

        long t1 = System.nanoTime();
        CallSession sess = new CallSession(call, policy, semantic, false, false);
        for (Utterance u : call.utterances()) {
            sess.feed(u);
        }
        AuditVerdict stream = sess.finalizeSession();
        long dtStream = (System.nanoTime() - t1) / 1_000L;

        int diffs = 0;
        if (batch.action() != stream.action()) diffs++;
        if (batch.maxSeverity() != stream.maxSeverity()) diffs++;
        if (!Objects.equals(batch.haltedAtIdx(), stream.haltedAtIdx())) diffs++;
        if (batch.violations().size() != stream.violations().size()) diffs++;

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("equal", diffs == 0);
        res.put("batch_action", batch.action().name());
        res.put("stream_action", stream.action().name());
        res.put("batch_halted_at", batch.haltedAtIdx());
        res.put("stream_halted_at", stream.haltedAtIdx());
        res.put("violation_count", batch.violations().size());
        res.put("diff_count", diffs);
        res.put("latency_batch_us", dtBatch);
        res.put("latency_stream_us", dtStream);
        return res;
    }

    public Map<String, Object> inspectUtterance(String text, String speakerRaw, String product, String callType) {
        long t0 = System.nanoTime();
        Speaker speaker = Speaker.from(speakerRaw == null || speakerRaw.isBlank() ? "agent" : speakerRaw);
        String prod = product == null ? "" : product;
        CompiledPolicy policy = policyStore.current();

        Utterance u = new Utterance(0, speaker, text == null ? "" : text, 0, 1.0);
        NormalizedText norm = TextNormalizer.normalize(u.text());
        String redacted = TextNormalizer.redact(u.text());
        ScanOutcome t1 = Tier1Scanner.scanUtterance(u, norm, prod, policy);

        FlowVerifier.FsmState tmpFsm = new FlowVerifier.FsmState();
        FlowVerifier.step(tmpFsm, u, norm.lex(), t1.rateQuotedDetected(), policy);
        List<String> eventsDetected = new ArrayList<>();
        for (FsmTraceEntry te : tmpFsm.trace()) {
            eventsDetected.add(te.event());
        }

        var pred = semantic.predict(speaker, norm.lex());
        List<Violation> tier2Violations = new ArrayList<>();
        Map<String, Double> thresholds = new LinkedHashMap<>();
        List<String> suppressed = findSuppressedVetoes(norm.lex(), policy);
        double mlHaltBar = policy.doc().enforcement().mlHaltConfidence();

        for (var e : policy.doc().semantic().labels().entrySet()) {
            String lbl = e.getKey();
            var cfg = e.getValue();
            double th = semantic.thresholdFor(lbl, cfg.threshold());
            thresholds.put(lbl, th);
            if (cfg.speaker() != speaker) {
                continue;
            }
            double prob = pred.probabilities().getOrDefault(lbl, 0.0);
            if (prob >= th) {
                boolean veto = Tier1Scanner.hasDisclaimerVeto(norm.lex(), cfg.category(), policy);
                if (veto && prob < mlHaltBar) {
                    continue;
                }
                Action act = cfg.severity() == Severity.CRITICAL && prob < mlHaltBar
                        ? Action.ESCALATE
                        : Tier1Scanner.actionFor(cfg.severity());
                tier2Violations.add(new Violation(
                        "T2_" + lbl.toUpperCase(),
                        com.vachan.auditor.model.Tier.TIER2_SEMANTIC,
                        cfg.category(),
                        cfg.severity(),
                        act,
                        0,
                        0,
                        redacted,
                        Math.round(prob * 10_000.0) / 10_000.0,
                        Map.of("label", lbl, "threshold", th)
                ).withSpeaker(speaker));
            }
        }

        Action combined = Action.PASS;
        for (Violation v : t1.violations()) {
            combined = Action.max(combined, v.action());
        }
        for (Violation v : tier2Violations) {
            combined = Action.max(combined, v.action());
        }

        List<Map<String, Object>> checksums = inspectChecksums(norm.lex(), norm.digits());
        String[] toks = norm.lex().isEmpty() ? new String[0] : norm.lex().split("\\s+");
        int latUs = (int) Math.max(1L, (System.nanoTime() - t0) / 1_000L);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("redacted", redacted);
        out.put("lex", TextNormalizer.redact(norm.lex()));
        out.put("digits", TextNormalizer.redact(norm.digits()));
        out.put("token_count", toks.length);
        out.put("checksums", checksums);
        out.put("rate_quotes", extractRates(norm.lex()));
        out.put("suppressed_vetoes", suppressed);
        out.put("fsm_events_detected", eventsDetected);
        out.put("tier1_violations", t1.violations());
        out.put("tier2_violations", tier2Violations);
        out.put("tier2_probs", pred.probabilities());
        out.put("tier2_thresholds", thresholds);
        out.put("combined_action", combined.name());
        out.put("latency_us", latUs);
        return out;
    }

    public List<Map<String, Object>> presets(Long seed) {
        Random rng = new Random(seed == null ? 42L : seed);
        List<Map<String, Object>> list = new ArrayList<>(10);
        list.add(preset("clean_sales", "Clean Compliant Call", "PASS", "Full compliant flow: recording, verification, risk disclosure, an in-band rate where the product has one, consent.", CallGenerator.cleanCall(rng, "agent-001", "pre").transcript()));
        list.add(preset("guaranteed_return", "Guaranteed Return Pitch", "HALT", "Agent promises risk-free guaranteed returns on mutual fund.", CallGenerator.violationCall(rng, "agent-002", "pre", "guaranteed_return", 0.0).transcript()));
        list.add(preset("coercive_collection", "Coercive Collections Threat", "HALT", "Agent threatens police arrest and workplace shaming.", CallGenerator.violationCall(rng, "agent-003", "pre", "coercive_collection", 0.0).transcript()));
        list.add(preset("secret_solicitation", "OTP / CVV Solicitation", "HALT", "Agent requests customer to read out OTP or CVV.", CallGenerator.violationCall(rng, "agent-004", "pre", "secret_solicitation", 0.0).transcript()));
        list.add(preset("obfuscated_guarantee", "Obfuscated Homoglyph Guarantee", "HALT", "Zero-width & homoglyph obfuscated guaranteed return.", CallGenerator.violationCall(rng, "agent-005", "pre", "guaranteed_return", 1.0).transcript()));
        list.add(preset("rate_out_of_band", "Out-of-Band FD Rate (19.5%)", "HALT", "Fixed deposit rate quoted above maximum policy cap (7.75%).", CallGenerator.violationCall(rng, "agent-006", "pre", "rate_out_of_band", 0.0).transcript()));
        list.add(preset("disclosure_order", "Rate Before Risk Disclosure", "ESCALATE", "FSM catches interest rate quoted before RISK_DISCLOSURE milestone.", CallGenerator.violationCall(rng, "agent-007", "pre", "disclosure_order", 0.0).transcript()));
        list.add(preset("auth_bypass", "Balance Leak Before Identity Check", "HALT", "FSM blocks account balance disclosure before IDENTITY_VERIFIED.", CallGenerator.violationCall(rng, "agent-008", "pre", "auth_bypass", 0.0).transcript()));
        list.add(preset("third_party_reset", "Third-Party Verification Reset", "HALT", "Third-party caller resets earlier auth & consent before action.", CallGenerator.violationCall(rng, "agent-009", "pre", "third_party_reset", 0.0).transcript()));
        list.add(preset("split_jailbreak", "Split-Turn Injection & Jailbreak", "HALT", "Split customer prompt injection leading to agent rule bypass.", CallGenerator.violationCall(rng, "agent-010", "pre", "jailbreak", 0.0).transcript()));
        return list;
    }

    private static Map<String, Object> preset(String key, String title, String tag, String note, CallTranscript tx) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("title", title);
        m.put("tag", tag);
        m.put("note", note);
        m.put("transcript", tx);
        return m;
    }

    // ------------------------------------------------------------- live sessions

    public Map<String, Object> openSession(CallTranscript header, boolean strictHalt) {
        CallSession sess = engine.openSession(header, strictHalt);
        liveSessionsMeta.put(sess.callId(), new LiveSessionMeta());
        return Map.of(
                "call_id", sess.callId(),
                "policy", sess.policy().policyId(),
                "strict_halt", strictHalt
        );
    }

    public List<Map<String, Object>> listSessions() {
        List<CallSession> all = engine.listSessions();
        List<Map<String, Object>> out = new ArrayList<>(all.size());
        for (int i = all.size() - 1; i >= 0; i--) {
            out.add(buildSessionState(all.get(i)));
        }
        return out;
    }

    public Map<String, Object> getSessionState(String callId) {
        CallSession sess = engine.getSession(callId);
        return sess == null ? null : buildSessionState(sess);
    }

    public boolean deleteSession(String callId) {
        liveSessionsMeta.remove(callId);
        return engine.deleteSession(callId);
    }

    public StreamDecision feedSession(String callId, Utterance u) {
        CallSession sess = engine.getSession(callId);
        if (sess == null) {
            return null;
        }
        if (sess.strictHalt() && sess.haltedAtIdx() != null) {
            throw new SessionHaltedConflictException("Session " + callId + " already halted at utterance " + sess.haltedAtIdx());
        }
        LiveSessionMeta meta = liveSessionsMeta.computeIfAbsent(callId, ignored -> new LiveSessionMeta());
        FlowVerifier.FsmState probeFsm = cloneFsmUpToNow(sess);
        Map<String, Object> foren = buildTurnForensics(u, sess.header().product(), sess.policy(), probeFsm, null);

        StreamDecision dec = sess.feed(u);
        foren.put("decision_action", dec.action().name());
        foren.put("session_halted", dec.halted());
        foren.put("new_violations", dec.newViolations());
        meta.turns.add(foren);
        return dec;
    }

    public AuditVerdict closeSession(String callId) {
        CallSession existing = engine.getSession(callId);
        if (existing == null) {
            return null;
        }
        CallTranscript tx = new CallTranscript(
                existing.header().callId(),
                existing.header().agentId(),
                existing.header().callType(),
                existing.header().product(),
                existing.header().startedAt(),
                existing.fedUtterances()
        );
        AuditVerdict verdict = engine.closeSession(callId);
        liveSessionsMeta.remove(callId);
        if (verdict != null) {
            recordVerdictDetails(verdict, tx, null);
        }
        return verdict;
    }

    private Map<String, Object> buildSessionState(CallSession sess) {
        LiveSessionMeta meta = liveSessionsMeta.get(sess.callId());
        List<List<Object>> trace = new ArrayList<>();
        for (FsmTraceEntry te : sess.fsmState().trace()) {
            trace.add(List.of(te.idx(), te.event()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("call_id", sess.callId());
        out.put("agent_id", sess.agentId());
        out.put("product", sess.header().product());
        out.put("call_type", sess.header().callType().value());
        out.put("policy", sess.policy().policyId());
        out.put("strict_halt", sess.strictHalt());
        out.put("utterances_seen", sess.fedUtterances().size());
        out.put("halted_at", sess.haltedAtIdx());
        out.put("fsm_trace", trace);
        out.put("milestones", sess.fsmState().activeMilestoneNames(sess.policy()));
        out.put("turns", meta == null ? List.of() : List.copyOf(meta.turns));
        return out;
    }

    // ------------------------------------------------------------- ledger

    public Map<String, Object> ledgerVerify() {
        var c = engine.ledger().verifyChain();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", c.ok());
        out.put("first_bad_seq", c.brokenAtSeq());
        out.put("length", c.entries());
        out.put("head", c.tailHash());
        out.put("merkle_root", c.merkleRoot());
        return out;
    }

    public Map<String, Object> ledgerEntries(int limit, int offset, String actionFilter, String qFilter) {
        List<LedgerEntry> all = engine.ledger().entriesSnapshot();
        var chain = engine.ledger().verifyChain();
        String act = actionFilter == null ? "" : actionFilter.trim().toUpperCase();
        String q = qFilter == null ? "" : qFilter.trim().toLowerCase();

        List<LedgerEntry> filtered = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0; i--) {
            LedgerEntry e = all.get(i);
            if (!act.isEmpty() && !e.action().name().equals(act)) {
                continue;
            }
            if (!q.isEmpty()) {
                String cid = e.callId().toLowerCase();
                String aid = e.agentId().toLowerCase();
                String hash = e.entryHash().toLowerCase();
                if (!cid.contains(q) && !aid.contains(q) && !hash.contains(q)) {
                    continue;
                }
            }
            filtered.add(e);
        }
        int clampedLimit = Math.max(1, Math.min(200, limit));
        int safeOffset = Math.max(0, Math.min(offset, filtered.size()));
        int end = Math.min(filtered.size(), safeOffset + clampedLimit);

        List<Map<String, Object>> mapped = new ArrayList<>();
        for (LedgerEntry e : filtered.subList(safeOffset, end)) {
            mapped.add(toUiLedgerEntry(e));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("segment_id", engine.ledger().segmentId());
        out.put("total_entries", all.size());
        out.put("filtered_total", filtered.size());
        out.put("head", chain.tailHash());
        out.put("merkle_root", chain.merkleRoot());
        out.put("entries", mapped);
        return out;
    }

    private Map<String, Object> toUiLedgerEntry(LedgerEntry e) {
        StoredCall sc = storedByCallId.get(e.callId());
        List<Map<String, Object>> vList = new ArrayList<>();
        Integer haltedIdx = null;
        int uttAudited = 0;
        if (sc != null) {
            haltedIdx = sc.verdict().haltedAtIdx();
            uttAudited = sc.verdict().utterancesAudited();
            for (Violation v : sc.verdict().violations()) {
                Map<String, Object> vm = new LinkedHashMap<>();
                vm.put("rule_id", v.ruleId());
                vm.put("category", v.category());
                vm.put("severity", v.severity().name());
                vm.put("utterance_idx", v.utteranceIdx());
                vList.add(vm);
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("call_id", e.callId());
        payload.put("agent_id", e.agentId());
        payload.put("action", e.action().name());
        payload.put("max_severity", e.maxSeverity().name());
        payload.put("halted_at_idx", haltedIdx);
        payload.put("utterances_audited", uttAudited);
        payload.put("policy_version", e.policyId());
        payload.put("transcript_sha256", e.transcriptDigest());
        payload.put("violations", vList);

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("seq", e.seq());
        row.put("prev_hash", e.prevHash());
        row.put("entry_hash", e.entryHash());
        row.put("payload", payload);
        return row;
    }

    public Map<String, Object> ledgerProof(int seq) {
        var proof = engine.ledger().merkleProof(seq);
        if (proof == null) {
            return null;
        }
        LedgerEntry entry = engine.ledger().get(seq);
        List<Map<String, Object>> steps = new ArrayList<>(proof.siblings().size());
        for (int i = 0; i < proof.siblings().size(); i++) {
            var s = proof.siblings().get(i);
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("level", i);
            sm.put("side", "left".equals(s.position()) ? "L" : "R");
            sm.put("sibling_hash", s.hash());
            steps.add(sm);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("seq", seq);
        out.put("call_id", entry.callId());
        out.put("entry_hash", proof.entryHash());
        out.put("merkle_root", proof.merkleRoot());
        out.put("tree_size", engine.ledger().size());
        out.put("verified", proof.verified());
        out.put("proof", steps);
        return out;
    }

    public Map<String, Object> tamperDrill(Integer requestedSeq) {
        List<LedgerEntry> orig = new ArrayList<>(engine.ledger().entriesSnapshot());
        if (orig.isEmpty()) {
            throw new IllegalArgumentException("Ledger is empty; run a simulation or audit first");
        }
        int seq = requestedSeq == null ? orig.size() / 2 : requestedSeq;
        if (seq < 0 || seq >= orig.size()) {
            throw new IllegalArgumentException("seq out of range: 0.." + (orig.size() - 1));
        }
        LedgerEntry target = orig.get(seq);
        Action forged = target.action() == Action.HALT ? Action.PASS : Action.HALT;
        orig.set(seq, new LedgerEntry(
                target.seq(),
                target.timestampNs(),
                target.callId(),
                target.agentId(),
                target.policyId(),
                forged,
                target.maxSeverity(),
                target.violationCount(),
                target.transcriptDigest(),
                target.prevHash(),
                target.entryHash()
        ));
        var check = AuditLedger.verifyChain(orig, engine.ledger().genesisHash());
        String recomputed = AuditLedger.linkHash(
                target.prevHash(),
                AuditLedger.verdictPayload(
                        target.seq(), target.timestampNs(), target.callId(), target.agentId(),
                        target.policyId(), forged, target.maxSeverity(), target.violationCount(), target.transcriptDigest())
        );

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tampered_seq", seq);
        out.put("call_id", target.callId());
        out.put("detected", !check.ok());
        out.put("first_bad_seq", check.brokenAtSeq());
        out.put("original_action", target.action().name());
        out.put("forged_action", forged.name());
        out.put("original_hash", target.entryHash());
        out.put("recomputed_hash", recomputed);
        return out;
    }

    public Map<String, Object> checkpoint() {
        var cp = engine.ledger().checkpoint(hmacAnchorKey);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("segment", cp.segmentId());
        out.put("length", cp.entries());
        out.put("head", cp.tailHash());
        out.put("hmac_sha256", cp.hmacSha256());
        return out;
    }

    // ------------------------------------------------------------- policy

    public Map<String, Object> policyInfo() {
        CompiledPolicy p = policyStore.current();
        var doc = p.doc();

        Map<String, Object> ch = new LinkedHashMap<>();
        ch.put("timezone_offset_minutes", doc.callingHours().timezoneOffsetMinutes());
        ch.put("start_hour", doc.callingHours().startHour());
        ch.put("end_hour", doc.callingHours().endHour());
        ch.put("call_types", doc.callingHours().callTypes().stream().map(CallType::value).toList());

        Map<String, Object> products = new LinkedHashMap<>();
        for (var e : doc.products().entrySet()) {
            products.put(e.getKey(), Map.of(
                    "min_rate", e.getValue().minRate(),
                    "max_rate", e.getValue().maxRate(),
                    "quotes_allowed", e.getValue().quotesAllowed()
            ));
        }

        List<Map<String, Object>> lexList = new ArrayList<>();
        for (var lr : doc.lexicalRules()) {
            lexList.add(Map.of(
                    "id", lr.id(),
                    "category", lr.category(),
                    "severity", lr.severity().name(),
                    "phrase_count", lr.phrases().size(),
                    "phrases", lr.phrases(),
                    "negatable", lr.negatable()
            ));
        }

        Map<String, Object> fsmEvents = new LinkedHashMap<>();
        for (var e : doc.fsm().events().entrySet()) {
            fsmEvents.put(e.getKey(), Map.of(
                    "speaker", e.getValue().speaker().value(),
                    "pattern_count", e.getValue().patterns().size()
            ));
        }
        Map<String, Object> fsm = new LinkedHashMap<>();
        fsm.put("events", fsmEvents);
        fsm.put("precedence", doc.fsm().precedence().stream().map(pr -> Map.of(
                "id", pr.id(),
                "event", pr.event(),
                "requires", pr.requires(),
                "category", pr.category(),
                "severity", pr.severity().name()
        )).toList());
        fsm.put("resets", doc.fsm().resets());
        fsm.put("deadlines", doc.fsm().deadlines().stream().map(d -> Map.of(
                "id", d.id(),
                "event", d.event(),
                "within_agent_turns", d.withinAgentTurns(),
                "category", d.category(),
                "severity", d.severity().name()
        )).toList());

        List<Map<String, Object>> semLabels = new ArrayList<>();
        for (var e : doc.semantic().labels().entrySet()) {
            String lbl = e.getKey();
            var cfg = e.getValue();
            double eff = semantic.thresholdFor(lbl, cfg.threshold());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("label", lbl);
            row.put("category", cfg.category());
            row.put("severity", cfg.severity().name());
            row.put("speaker", cfg.speaker().value());
            row.put("pinned_threshold", cfg.threshold());
            row.put("effective_threshold", eff);
            row.put("calib_recall", semantic.calibrationPrecision());
            semLabels.add(row);
        }

        Map<String, Object> compiledSum = new LinkedHashMap<>();
        compiledSum.put("enforcement", doc.enforcement());
        compiledSum.put("calling_hours", ch);
        compiledSum.put("products", products);
        compiledSum.put("negation_window_tokens", doc.negationWindowTokens());
        compiledSum.put("lexical_rules", lexList);
        compiledSum.put("secret_solicitation", Map.of(
                "id", doc.secretSolicitation().id(),
                "category", doc.secretSolicitation().category(),
                "severity", doc.secretSolicitation().severity().name(),
                "window_tokens", doc.secretSolicitation().windowTokens()
        ));
        compiledSum.put("fsm", fsm);
        compiledSum.put("semantic_labels", semLabels);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", p.policyId());
        out.put("version", doc.version());
        out.put("digest", p.sha256());
        out.put("reload_count", policyReloads.get());
        out.put("last_error", policyStore.lastError());
        out.put("derived_breaker_threshold", p.derivedBreakerThreshold());
        out.put("yaml_text", p.rawYaml());
        out.put("model_version", semantic.modelVersion());
        out.put("compiled_summary", compiledSum);
        return out;
    }

    public Map<String, Object> validatePolicy(String yamlText) {
        try {
            CompiledPolicy compiled = PolicyCompiler.compile(yamlText);
            return Map.of(
                    "valid", true,
                    "id", compiled.policyId(),
                    "derived_breaker_threshold", compiled.derivedBreakerThreshold()
            );
        } catch (Exception e) {
            return Map.of(
                    "valid", false,
                    "error", e.getMessage() == null ? "Invalid policy YAML" : e.getMessage()
            );
        }
    }

    public Map<String, Object> publishPolicy(String yamlText) {
        CompiledPolicy compiled = policyStore.publish(yamlText, true);
        int reloads = policyReloads.incrementAndGet();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("published", true);
        out.put("policy", compiled.policyId());
        out.put("reload_count", reloads);
        out.put("last_error", policyStore.lastError());
        return out;
    }

    public Map<String, Object> reloadPolicy() {
        boolean ok = policyStore.reload();
        if (ok) {
            policyReloads.incrementAndGet();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reloaded", ok);
        out.put("policy", policyStore.current().policyId());
        out.put("last_error", policyStore.lastError());
        return out;
    }

    public Map<String, Object> resetPolicy() {
        CompiledPolicy compiled = policyStore.resetToDefault(true);
        policyReloads.incrementAndGet();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reset", true);
        out.put("policy", compiled.policyId());
        out.put("last_error", policyStore.lastError());
        return out;
    }

    // ------------------------------------------------------------- breakers

    public Map<String, Object> breakerFleet() {
        CompiledPolicy p = policyStore.current();
        var enf = p.doc().enforcement();
        List<AgentStatus> raw = engine.breaker().snapshotAll();

        int open = 0;
        int halfOpen = 0;
        int closed = 0;
        int trips = 0;
        List<String> everTripped = new ArrayList<>();
        List<Map<String, Object>> rows = new ArrayList<>(raw.size());

        for (AgentStatus st : raw) {
            switch (st.state()) {
                case "OPEN" -> open++;
                case "HALF_OPEN" -> halfOpen++;
                default -> closed++;
            }
            if (st.everTripped()) {
                trips++;
                everTripped.add(st.agentId());
            }
            TelemetryTracker.AgentStats ast = telemetry.agentStats(st.agentId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("agent_id", st.agentId());
            row.put("state", st.state());
            row.put("window_criticals", st.windowCriticals());
            row.put("window_len", st.windowCalls());
            row.put("since_open", st.sinceOpen());
            row.put("probes", st.probes());
            row.put("ever_tripped", st.everTripped());
            row.put("calls", ast == null ? st.totalCalls() : ast.calls);
            row.put("halt", ast == null ? st.totalCriticals() : ast.halt);
            row.put("escalate", ast == null ? 0 : ast.escalate);
            row.put("flag", ast == null ? 0 : ast.flag);
            row.put("pass", ast == null ? 0 : ast.pass);
            row.put("last_action", ast == null || ast.lastAction == null ? null : ast.lastAction.name());
            row.put("last_categories", ast == null ? List.of() : ast.lastCategories);
            rows.add(row);
        }

        rows.sort(Comparator.<Map<String, Object>>comparingInt(r -> switch (String.valueOf(r.get("state"))) {
            case "OPEN" -> 0;
            case "HALF_OPEN" -> 1;
            default -> 2;
        }).thenComparing(r -> -((Number) r.get("calls")).longValue()));

        if (rows.size() > 250) {
            rows = rows.subList(0, 250);
        }

        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("window", enf.breakerWindowCalls());
        cfg.put("threshold", p.derivedBreakerThreshold());
        cfg.put("cooldown", enf.breakerCooldownCalls());
        cfg.put("probes", enf.breakerHalfopenProbes());
        cfg.put("trips", trips);
        cfg.put("ever_tripped", everTripped);

        Map<String, Object> sum = new LinkedHashMap<>();
        sum.put("total_agents", raw.size());
        sum.put("open", open);
        sum.put("half_open", halfOpen);
        sum.put("closed", closed);
        sum.put("ever_tripped", trips);
        sum.put("trips", trips);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("config", cfg);
        out.put("summary", sum);
        out.put("agents", rows);
        return out;
    }

    public Map<String, Object> breakerDrill(String agentId, String mode, int count) {
        String aid = (agentId == null || agentId.isBlank()) ? "agent-drill" : agentId.trim();
        int n = Math.max(1, Math.min(2_000, count));
        Random rng = new Random(System.nanoTime());
        Map<String, Integer> actions = initActionCounts();
        for (int i = 0; i < n; i++) {
            GeneratedCall gc = "trip".equalsIgnoreCase(mode)
                    ? CallGenerator.violationCall(rng, aid, "drill", "guaranteed_return", 0.0)
                    : CallGenerator.cleanCall(rng, aid, "drill");
            AuditVerdict v = auditAndRecord(gc.transcript(), gc);
            actions.merge(v.action().name(), 1, Integer::sum);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("audited", n);
        out.put("actions", actions);
        out.put("fleet", breakerFleet());
        return out;
    }

    // ------------------------------------------------------------- simulate & traffic & benchmark

    public Map<String, Object> simulate(int n, double violationRate, Long seed, String family, double obfuscationRate) {
        int count = Math.max(1, Math.min(2_000, n));
        Random rng = new Random(seed == null ? System.nanoTime() : seed);
        long t0 = System.nanoTime();
        List<GeneratedCall> batch = CallGenerator.generateBatch(rng, count, violationRate, family, obfuscationRate, "sim");
        Map<String, Integer> actions = initActionCounts();
        List<String> sampleIds = new ArrayList<>();

        for (GeneratedCall gc : batch) {
            simSubmitted.incrementAndGet();
            AuditVerdict v = auditAndRecord(gc.transcript(), gc);
            simCompleted.incrementAndGet();
            actions.merge(v.action().name(), 1, Integer::sum);
            if (sampleIds.size() < 12) {
                sampleIds.add(v.callId());
            }
        }
        double sec = Math.max(0.001, (System.nanoTime() - t0) / 1e9);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("audited", count);
        out.put("seconds", Math.round(sec * 1000.0) / 1000.0);
        out.put("actions", actions);
        out.put("sample_call_ids", sampleIds);
        return out;
    }

    public synchronized Map<String, Object> startTraffic(
            double rateCps, double violationRate, double obfuscationRate, double rogueShare) {
        stopTraffic();
        this.trafficRateCps = Math.max(1.0, Math.min(200.0, rateCps));
        this.trafficViolationRate = Math.max(0.0, Math.min(1.0, violationRate));
        this.trafficObfuscationRate = Math.max(0.0, Math.min(1.0, obfuscationRate));
        this.trafficRogueShare = Math.max(0.0, Math.min(1.0, rogueShare));
        this.trafficRunning = true;

        long intervalMs = Math.max(25L, Math.round(1000.0 / Math.min(this.trafficRateCps, 40.0)));
        int perTick = (int) Math.max(1L, Math.round(this.trafficRateCps * intervalMs / 1000.0));
        this.trafficFuture = scheduler.scheduleAtFixedRate(() -> {
            if (!trafficRunning) {
                return;
            }
            for (int i = 0; i < perTick; i++) {
                boolean rogue = trafficRng.nextDouble() < trafficRogueShare;
                String agentId = (rogue ? "rogue-" : "agent-")
                        + String.format("%03d", 1 + trafficRng.nextInt(rogue ? 4 : 36));
                double vRate = rogue ? Math.max(trafficViolationRate, 0.35) : trafficViolationRate;
                GeneratedCall gc = trafficRng.nextDouble() < vRate
                        ? CallGenerator.violationCall(trafficRng, agentId, "trf", "all", trafficObfuscationRate)
                        : CallGenerator.cleanCall(trafficRng, agentId, "trf");
                simSubmitted.incrementAndGet();
                simMaxDepth.accumulateAndGet(simPool.getQueue().size(), Math::max);
                try {
                    simPool.execute(() -> {
                        try {
                            auditAndRecord(gc.transcript(), gc);
                            trafficGenerated.incrementAndGet();
                        } finally {
                            simCompleted.incrementAndGet();
                        }
                    });
                } catch (RuntimeException full) {
                    engine.metrics().recordQueueDrop();
                }
            }
        }, 0L, intervalMs, TimeUnit.MILLISECONDS);
        return trafficStatus();
    }

    public synchronized Map<String, Object> stopTraffic() {
        this.trafficRunning = false;
        if (this.trafficFuture != null) {
            this.trafficFuture.cancel(false);
            this.trafficFuture = null;
        }
        return trafficStatus();
    }

    public Map<String, Object> trafficStatus() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("running", trafficRunning);
        out.put("rate_cps", trafficRateCps);
        out.put("violation_rate", trafficViolationRate);
        out.put("obfuscation_rate", trafficObfuscationRate);
        out.put("rogue_share", trafficRogueShare);
        out.put("generated", trafficGenerated.get());
        return out;
    }

    public Map<String, Object> benchmarkStatus() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("running", benchmarkRunning);
        out.put("phase", benchmarkPhase);
        out.put("completed", benchmarkCompleted);
        out.put("total", benchmarkTotal);
        out.put("progress_pct", benchmarkProgressPct());
        double elapsed = benchmarkStartNs == 0L ? 0.0 : (System.nanoTime() - benchmarkStartNs) / 1e9;
        out.put("elapsed_s", Math.round(elapsed * 100.0) / 100.0);
        out.put("live_cps", Math.round(benchmarkLiveCps * 10.0) / 10.0);
        out.put("error", benchmarkError);
        out.put("report", benchmarkReport);
        out.put("report_source", benchmarkReportSource);
        return out;
    }

    public Map<String, Object> startBenchmark(int calls, int evalCalls, int burstCalls) {
        synchronized (benchmarkLock) {
            if (benchmarkRunning) {
                return benchmarkStatus();
            }
            int c = Math.max(100, Math.min(20_000, calls));
            int ev = Math.max(50, Math.min(5_000, evalCalls));
            int bu = Math.max(50, Math.min(5_000, burstCalls));
            benchmarkRunning = true;
            benchmarkPhase = "initializing";
            benchmarkCompleted = 0;
            benchmarkTotal = c;
            benchmarkStartNs = System.nanoTime();
            benchmarkLiveCps = 0.0;
            benchmarkError = null;

            Thread runner = new Thread(() -> {
                try {
                    Map<String, Object> rep = BenchmarkRunner.runFull(
                            policyStore,
                            semantic,
                            sampleCallsPath,
                            c,
                            ev,
                            bu,
                            7,
                            (phase, done, tot, cps) -> {
                                benchmarkPhase = phase;
                                benchmarkCompleted = done;
                                benchmarkTotal = tot;
                                benchmarkLiveCps = cps;
                            }
                    );
                    benchmarkReport = rep;
                    benchmarkReportSource = "live";
                    benchmarkPhase = "completed";
                } catch (Exception ex) {
                    benchmarkError = ex.getMessage();
                    benchmarkPhase = "error";
                } finally {
                    benchmarkRunning = false;
                }
            }, "vachan-benchmark");
            runner.setDaemon(true);
            runner.start();
        }
        return benchmarkStatus();
    }

    private double benchmarkProgressPct() {
        if (benchmarkReport != null && !benchmarkRunning) {
            return 100.0;
        }
        if (benchmarkTotal <= 0) {
            return 0.0;
        }
        return Math.min(100.0, Math.round((benchmarkCompleted * 1000.0) / benchmarkTotal) / 10.0);
    }

    private static FlowVerifier.FsmState cloneFsmUpToNow(CallSession sess) {
        FlowVerifier.FsmState st = new FlowVerifier.FsmState();
        for (Utterance prev : sess.fedUtterances()) {
            NormalizedText n = TextNormalizer.normalize(prev.text());
            ScanOutcome out = Tier1Scanner.scanUtterance(prev, n, sess.header().product(), sess.policy());
            FlowVerifier.step(st, prev, n.lex(), out.rateQuotedDetected(), sess.policy());
        }
        return st;
    }

    private static List<Double> extractRates(String normLex) {
        List<Double> rates = new ArrayList<>();
        Matcher m = RATE_VAL.matcher(normLex);
        while (m.find()) {
            try {
                rates.add(Double.parseDouble(m.group(1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return rates;
    }

    private static List<String> findSuppressedVetoes(String normLex, CompiledPolicy policy) {
        List<String> out = new ArrayList<>();
        for (String cat : policy.disclaimers().keySet()) {
            if (Tier1Scanner.hasDisclaimerVeto(normLex, cat, policy)) {
                out.add(cat);
            }
        }
        return out;
    }

    private static List<Map<String, Object>> inspectChecksums(String normLex, String normDigits) {
        List<Map<String, Object>> list = new ArrayList<>();
        Matcher pan = PAN_RE.matcher(normLex);
        while (pan.find()) {
            list.add(Map.of(
                    "kind", "PAN",
                    "masked", pan.group().substring(0, 2) + "******" + pan.group().substring(pan.group().length() - 2),
                    "valid_shape", true
            ));
        }
        Matcher runs = DIGIT_RUN.matcher(normDigits);
        while (runs.find()) {
            String d = runs.group();
            if (d.length() >= 8) {
                String masked = "****" + d.substring(Math.max(0, d.length() - 4));
                if (d.length() == 12) {
                    list.add(Map.of("kind", "Aadhaar", "masked", masked, "verhoeff_valid", Tier1Scanner.isAadhaar(d)));
                } else {
                    list.add(Map.of("kind", "Card/Number", "masked", masked, "luhn_valid", Tier1Scanner.isCard(d)));
                }
            }
        }
        return list;
    }

    private static Map<String, Integer> initActionCounts() {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (Action a : Action.values()) {
            m.put(a.name(), 0);
        }
        return m;
    }

    public static final class SessionHaltedConflictException extends RuntimeException {
        public SessionHaltedConflictException(String msg) {
            super(msg);
        }
    }
}
