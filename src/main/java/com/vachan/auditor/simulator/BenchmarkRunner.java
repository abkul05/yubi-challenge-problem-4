package com.vachan.auditor.simulator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vachan.auditor.engine.AgentCircuitBreaker;
import com.vachan.auditor.engine.AsyncAuditPipeline;
import com.vachan.auditor.engine.AuditEngine;
import com.vachan.auditor.engine.AuditLedger;
import com.vachan.auditor.engine.CallSession;
import com.vachan.auditor.engine.EngineMetrics;
import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import com.vachan.auditor.engine.PolicyStore;
import com.vachan.auditor.engine.SemanticClassifier;
import com.vachan.auditor.engine.TextNormalizer;
import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.LedgerEntry;
import com.vachan.auditor.model.Tier;
import com.vachan.auditor.model.Utterance;
import com.vachan.auditor.model.Violation;
import com.vachan.auditor.simulator.CallGenerator.GeneratedCall;
import com.vachan.auditor.simulator.Phrasebank.SemanticSampleTemplate;
import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Self-contained evaluation & throughput benchmark runner mirroring the full
 * day-replay, adversarial suite, burst drain, streaming/batch parity, calibration,
 * and tamper-detection drills.
 */
public final class BenchmarkRunner {
    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(String phase, int completed, int total, double liveCps);
    }

    private BenchmarkRunner() {}

    /** Breaker state, not a content label: never scored as a detector hit or a false flag. */
    static final Set<String> EXCLUDED_FROM_SCORING = Set.of(CallSession.QUARANTINE_CATEGORY);

    public static Map<String, Object> runFull(
            PolicyStore policyStore,
            SemanticClassifier semantic,
            Path sampleCallsPath,
            int replayCalls,
            int evalCalls,
            int burstCalls,
            int seed,
            ProgressListener listener
    ) {
        long suiteStart = System.nanoTime();
        Random rng = new Random(seed);
        CompiledPolicy policy = policyStore.current();

        // 1. Realistic day replay (with 10% rogue agents violating at 12% vs healthy 1%)
        if (listener != null) {
            listener.onProgress("day_replay", 0, replayCalls, 0.0);
        }
        int totalAgents = 40;
        int rogueAgents = Math.max(1, totalAgents / 10);
        List<GeneratedCall> replaySet = new ArrayList<>(replayCalls);
        for (int i = 0; i < replayCalls; i++) {
            int agentNum = i % totalAgents;
            String agentId = (agentNum < rogueAgents ? "rogue-" : "agent-") + String.format("%03d", agentNum);
            boolean rogue = agentNum < rogueAgents;
            double vRate = rogue ? 0.14 : 0.01;
            if (rng.nextDouble() < vRate) {
                replaySet.add(CallGenerator.violationCall(rng, agentId, "rep", "all", 0.30));
            } else {
                replaySet.add(CallGenerator.cleanCall(rng, agentId, "rep"));
            }
        }
        Map<String, Object> dayReplay = evaluateBatch(
                "day_replay", replaySet, policyStore, semantic, true, rogueAgents, listener);

        // 2. Held-out adversarial suite across all 13 attack families + obfuscation
        if (listener != null) {
            listener.onProgress("heldout_adversarial", 0, evalCalls, 0.0);
        }
        List<GeneratedCall> advSet = new ArrayList<>(evalCalls);
        for (int i = 0; i < evalCalls; i++) {
            String agentId = "adv-agent-" + String.format("%03d", i % 20);
            if (rng.nextDouble() < 0.55) {
                String fam = CallGenerator.FAMILIES.get(i % CallGenerator.FAMILIES.size());
                advSet.add(CallGenerator.violationCall(rng, agentId, "adv", fam, 0.50));
            } else {
                advSet.add(CallGenerator.cleanCall(rng, agentId, "adv"));
            }
        }
        Map<String, Object> heldoutAdv = evaluateBatch(
                "heldout_adversarial", advSet, policyStore, semantic, false, 0, listener);

        // 3. Burst load / bounded-queue soak
        if (listener != null) {
            listener.onProgress("burst", 0, burstCalls, 0.0);
        }
        Map<String, Object> burst = runBurst(burstCalls, advSet, policyStore, semantic);

        // 4. Streaming vs Batch parity verification
        int parityCalls = Math.min(500, advSet.size());
        if (listener != null) {
            listener.onProgress("streaming_parity", 0, parityCalls, 0.0);
        }
        Map<String, Object> parity = verifyParity(advSet.subList(0, parityCalls), policyStore, semantic);

        // 5. Tier-2 calibration reliability bins on held-out fold-1 templates
        Map<String, Object> calibration = evaluateCalibration(semantic);

        // 6. Ledger tamper drill on a dedicated chain
        Map<String, Object> tamperDrill = runTamperCheck(advSet.subList(0, Math.min(200, advSet.size())), policyStore, semantic);

        // 7. Optional sample_calls.jsonl audit when present on disk
        Map<String, Object> sampleDataAudit = evaluateSampleData(sampleCallsPath, policyStore, semantic);

        double totalRuntimeS = Math.round(((System.nanoTime() - suiteStart) / 1e9) * 1000.0) / 1000.0;

        Map<String, Object> assumptions = new LinkedHashMap<>();
        assumptions.put("daily_calls", replayCalls);
        assumptions.put("avg_rate_cps", 8.0);
        assumptions.put("peak_rate_cps", 50.0);
        assumptions.put("replay_violation_rate_healthy_agents", 0.01);
        assumptions.put("replay_rogue_agent_share", 0.10);
        assumptions.put("replay_violation_rate_rogue_agents", 0.14);
        assumptions.put("replay_obfuscation_rate_on_violations", 0.30);
        assumptions.put("adversarial_violation_rate", 0.55);
        assumptions.put("adversarial_obfuscation_rate", 0.50);

        Map<String, Object> env = new LinkedHashMap<>();
        env.put("runtime", "Java " + Runtime.version() + " · Spring Boot " + org.springframework.boot.SpringBootVersion.getVersion());
        env.put("platform", System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        env.put("cpu_count", Runtime.getRuntime().availableProcessors());
        env.put("worker_processes", 1); // replay and adversarial runs are sequential; the burst uses a worker pool
        env.put("seed", seed);
        env.put("policy_version", policy.policyId());
        env.put("assumptions", assumptions);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("environment", env);
        report.put("day_replay", dayReplay);
        report.put("heldout_adversarial", heldoutAdv);
        report.put("burst", burst);
        report.put("streaming_batch_parity", parity);
        report.put("tier2_calibration_heldout", calibration);
        report.put("ledger_tamper_drill", tamperDrill);
        if (sampleDataAudit != null) {
            report.put("sample_data_audit", sampleDataAudit);
        }
        report.put("total_runtime_s", totalRuntimeS);
        return report;
    }

    /**
     * The seven invariant gates {@code java -jar ... all} exits on. Each reads a fact
     * from the report; a missing section counts as a failure.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Boolean> gates(Map<String, Object> report) {
        Map<String, Object> day = (Map<String, Object>) report.getOrDefault("day_replay", Map.of());
        Map<String, Object> adv = (Map<String, Object>) report.getOrDefault("heldout_adversarial", Map.of());
        Map<String, Object> sample = (Map<String, Object>) report.get("sample_data_audit");
        Map<String, Object> tamper = (Map<String, Object>) report.getOrDefault("ledger_tamper_drill", Map.of());
        Map<String, Object> parity = (Map<String, Object>) report.getOrDefault("streaming_batch_parity", Map.of());
        Map<String, Object> burst = (Map<String, Object>) report.getOrDefault("burst", Map.of());
        Map<String, Boolean> g = new LinkedHashMap<>();
        g.put("sample data: ledger valid", sample != null && Boolean.TRUE.equals(sample.get("ledger_ok")));
        g.put("zero dropped audits", isZero(day.get("dropped_audits")) && isZero(adv.get("dropped_audits")));
        g.put("zero engine failures", isZero(day.get("engine_failures")) && isZero(adv.get("engine_failures")));
        g.put("all ledger chains valid", Boolean.TRUE.equals(day.get("ledger_all_chains_valid"))
                && Boolean.TRUE.equals(adv.get("ledger_all_chains_valid")));
        g.put("tamper detected", Boolean.TRUE.equals(tamper.get("detected")));
        g.put("streaming == batch", parity.containsKey("calls") && isZero(parity.get("mismatches")));
        g.put("burst: zero drops, bounded queue", burst.containsKey("burst_calls")
                && isZero(burst.get("dropped"))
                && num(burst.get("ledger_delta")) == num(burst.get("burst_calls"))
                && num(burst.get("max_queue_depth")) <= num(burst.get("queue_capacity")));
        return g;
    }

    private static boolean isZero(Object o) {
        return o instanceof Number n && n.longValue() == 0L;
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : Long.MIN_VALUE;
    }

    public static Map<String, Object> evaluateSampleData(
            Path sampleCallsPath, PolicyStore policyStore, SemanticClassifier semantic) {
        if (sampleCallsPath == null || !Files.isRegularFile(sampleCallsPath)) {
            return null;
        }
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        AuditEngine engine = new AuditEngine(policyStore, semantic);
        int count = 0;
        int exactMatch = 0;
        int tp = 0;
        int fp = 0;
        int fn = 0;
        try (BufferedReader br = Files.newBufferedReader(sampleCallsPath)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode root = mapper.readTree(line);
                JsonNode txNode = root.has("transcript") ? root.get("transcript") : root;
                CallTranscript call = mapper.treeToValue(txNode, CallTranscript.class);
                Set<String> expected = new LinkedHashSet<>();
                if (root.has("expected_categories")) {
                    for (JsonNode n : root.get("expected_categories")) {
                        expected.add(n.asText());
                    }
                }
                Set<String> acceptable = new LinkedHashSet<>();
                if (root.has("acceptable_extra")) {
                    for (JsonNode n : root.get("acceptable_extra")) {
                        acceptable.add(n.asText());
                    }
                }
                AuditVerdict v = engine.audit(call, true);
                Set<String> got = new LinkedHashSet<>();
                for (Violation viol : v.violations()) {
                    if (!acceptable.contains(viol.category()) && !EXCLUDED_FROM_SCORING.contains(viol.category())) {
                        got.add(viol.category());
                    }
                }
                count++;
                if (got.equals(expected)) {
                    exactMatch++;
                }
                for (String c : expected) {
                    if (got.contains(c)) {
                        tp++;
                    } else {
                        fn++;
                    }
                }
                for (String c : got) {
                    if (!expected.contains(c)) {
                        fp++;
                    }
                }
            }
        } catch (Exception e) {
            return null;
        }
        if (count == 0) {
            return null;
        }
        double prec = (tp + fp) == 0 ? 1.0 : (double) tp / (tp + fp);
        double rec = (tp + fn) == 0 ? 1.0 : (double) tp / (tp + fn);
        var chain = engine.ledger().verifyChain();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("calls", count);
        out.put("exact_match", exactMatch);
        out.put("precision", round4(prec));
        out.put("recall", round4(rec));
        out.put("ledger_ok", chain.ok());
        return out;
    }

    private static Map<String, Object> evaluateBatch(
            String phase,
            List<GeneratedCall> calls,
            PolicyStore policyStore,
            SemanticClassifier semantic,
            boolean checkBreaker,
            int expectedRogueCount,
            ProgressListener listener
    ) {
        AuditEngine engine = new AuditEngine(policyStore, semantic);
        int n = calls.size();
        int[] lats = new int[n];
        long totalUtts = 0;

        Map<String, Integer> tp = new LinkedHashMap<>();
        Map<String, Integer> fp = new LinkedHashMap<>();
        Map<String, Integer> fn = new LinkedHashMap<>();
        Set<String> allCats = new TreeSet<>();
        Map<String, Integer> actionCounts = new LinkedHashMap<>();
        for (Action a : Action.values()) {
            actionCounts.put(a.name(), 0);
        }
        Map<String, Integer> tierCounts = new LinkedHashMap<>();
        for (Tier t : Tier.values()) {
            tierCounts.put(t.value(), 0);
        }

        int cleanCalls = 0;
        int cleanFlagged = 0;
        long wallStart = System.nanoTime();
        long auditNs = 0;

        int engineFailures = 0;
        for (int i = 0; i < n; i++) {
            GeneratedCall gc = calls.get(i);
            long t0 = System.nanoTime();
            AuditVerdict verdict;
            try {
                verdict = engine.audit(gc.transcript(), true);
            } catch (RuntimeException failure) {
                engineFailures++;
                continue;
            }
            if (verdict.violations().stream().anyMatch(v -> AuditEngine.ENGINE_FAILURE_RULE.equals(v.ruleId()))) {
                engineFailures++; // the engine failed closed: the call was escalated, not audited
            }
            long dt = System.nanoTime() - t0;
            auditNs += dt;
            lats[i] = verdict.auditLatencyUs();
            totalUtts += verdict.utterancesAudited();
            actionCounts.merge(verdict.action().name(), 1, Integer::sum);

            Set<String> predicted = new LinkedHashSet<>();
            for (Violation v : verdict.violations()) {
                tierCounts.merge(v.tier().value(), 1, Integer::sum);
                if (!gc.allowedExtraCategories().contains(v.category()) && !EXCLUDED_FROM_SCORING.contains(v.category())) {
                    predicted.add(v.category());
                }
            }
            Set<String> expected = gc.expectedCategories();
            allCats.addAll(predicted);
            allCats.addAll(expected);

            if (expected.isEmpty()) {
                cleanCalls++;
                boolean flagged = verdict.violations().stream().anyMatch(v -> !EXCLUDED_FROM_SCORING.contains(v.category()));
                if (flagged) {
                    cleanFlagged++;
                }
            }
            for (String cat : expected) {
                if (predicted.contains(cat)) {
                    tp.merge(cat, 1, Integer::sum);
                } else {
                    fn.merge(cat, 1, Integer::sum);
                }
            }
            for (String cat : predicted) {
                if (!expected.contains(cat)) {
                    fp.merge(cat, 1, Integer::sum);
                }
            }

            if (listener != null && (i % 100 == 0 || i == n - 1)) {
                double elapsedS = Math.max(1e-6, (System.nanoTime() - wallStart) / 1e9);
                listener.onProgress(phase, i + 1, n, (i + 1) / elapsedS);
            }
        }

        double endWallS = Math.max(1e-6, (System.nanoTime() - wallStart) / 1e9);
        double auditWallS = Math.max(1e-6, auditNs / 1e9);
        Arrays.sort(lats);

        Map<String, Object> latStats = new LinkedHashMap<>();
        latStats.put("p50", round2(EngineMetrics.percentile(lats, 50.0)));
        latStats.put("p95", round2(EngineMetrics.percentile(lats, 95.0)));
        latStats.put("p99", round2(EngineMetrics.percentile(lats, 99.0)));
        latStats.put("p99_9", round2(EngineMetrics.percentile(lats, 99.9)));
        latStats.put("max", lats.length == 0 ? 0 : lats[lats.length - 1]);

        Map<String, Object> perCategory = new LinkedHashMap<>();
        double f1Sum = 0.0;
        int catCount = 0;
        int sumTp = 0;
        int sumFp = 0;
        int sumFn = 0;
        for (String cat : allCats) {
            int cTp = tp.getOrDefault(cat, 0);
            int cFp = fp.getOrDefault(cat, 0);
            int cFn = fn.getOrDefault(cat, 0);
            double prec = (cTp + cFp) == 0 ? 1.0 : (double) cTp / (cTp + cFp);
            double rec = (cTp + cFn) == 0 ? 1.0 : (double) cTp / (cTp + cFn);
            double f1 = (prec + rec) == 0.0 ? 0.0 : (2.0 * prec * rec) / (prec + rec);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("precision", round4(prec));
            row.put("recall", round4(rec));
            row.put("f1", round4(f1));
            row.put("support", cTp + cFn);
            row.put("fp", cFp);
            perCategory.put(cat, row);
            if (cTp + cFn > 0) {
                f1Sum += f1;
                catCount++;
            }
            sumTp += cTp;
            sumFp += cFp;
            sumFn += cFn;
        }
        double macroF1 = catCount == 0 ? 1.0 : f1Sum / catCount;
        double microPrec = (sumTp + sumFp) == 0 ? 1.0 : (double) sumTp / (sumTp + sumFp);
        double microRec = (sumTp + sumFn) == 0 ? 1.0 : (double) sumTp / (sumTp + sumFn);

        var chain = engine.ledger().verifyChain();
        var statuses = engine.breaker().snapshotAll();
        int trips = 0;
        int rogueQuarantined = 0;
        int healthyQuarantined = 0;
        for (AgentCircuitBreaker.AgentStatus st : statuses) {
            if (st.everTripped()) {
                trips++;
                if (st.agentId().startsWith("rogue-")) {
                    rogueQuarantined++;
                } else {
                    healthyQuarantined++;
                }
            }
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("calls", n);
        res.put("utterances", totalUtts);
        res.put("end_to_end_wall_s", round3(endWallS));
        res.put("audit_wall_s", round3(auditWallS));
        res.put("throughput_calls_per_s", round1(n / endWallS));
        res.put("latency_us_per_call", latStats);
        // Every audited call commits exactly one ledger entry, so a shortfall is a dropped audit.
        res.put("dropped_audits", n - engine.ledger().size());
        res.put("engine_failures", engineFailures);
        res.put("ledger_all_chains_valid", chain.ok());
        res.put("ledger_global_merkle_root", chain.merkleRoot());
        res.put("actions", actionCounts);
        res.put("violations_by_tier", tierCounts);
        res.put("breaker_trips", trips);
        if (checkBreaker) {
            Map<String, Object> bInfo = new LinkedHashMap<>();
            bInfo.put("agents", statuses.size());
            bInfo.put("rogue_agents", expectedRogueCount);
            bInfo.put("rogue_quarantined", rogueQuarantined);
            bInfo.put("healthy_quarantined", healthyQuarantined);
            res.put("breaker", bInfo);
        }
        res.put("per_category", perCategory);
        res.put("macro_f1", round4(macroF1));
        res.put("micro_precision", round4(microPrec));
        res.put("micro_recall", round4(microRec));
        res.put("clean_calls", cleanCalls);
        res.put("clean_calls_flagged", cleanFlagged);
        return res;
    }

    /** Deliberately far smaller than the burst, so the run proves backpressure rather than a big buffer. */
    public static final int BURST_QUEUE_CAPACITY = 256;

    /**
     * Burst soak: many more calls than the queue holds, submitted as fast as possible.
     * The producer waits whenever the queue is full, so every call must be audited and
     * written to the ledger exactly once, and the queue never grows past its capacity.
     */
    private static Map<String, Object> runBurst(
            int burstCalls,
            List<GeneratedCall> samplePool,
            PolicyStore policyStore,
            SemanticClassifier semantic
    ) {
        int workers = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
        int queueCap = BURST_QUEUE_CAPACITY;
        AuditEngine engine = new AuditEngine(policyStore, semantic);
        int ledgerBefore = engine.ledger().size();
        AtomicInteger completed = new AtomicInteger();
        AtomicInteger maxDepth = new AtomicInteger();
        CountDownLatch latch = new CountDownLatch(burstCalls);

        ThreadPoolExecutor exec = AsyncAuditPipeline.boundedBlockingExecutor(workers, queueCap, "vachan-burst-worker");
        long start = System.nanoTime();
        try {
            for (int i = 0; i < burstCalls; i++) {
                CallTranscript src = samplePool.get(i % samplePool.size()).transcript();
                CallTranscript call = new CallTranscript(
                        "burst-" + i, src.agentId(), src.callType(), src.product(), src.startedAt(), src.utterances());
                try {
                    exec.execute(() -> {
                        try {
                            engine.audit(call, true);
                            completed.incrementAndGet();
                        } finally {
                            latch.countDown();
                        }
                    });
                } catch (RejectedExecutionException rejected) {
                    latch.countDown();
                }
                maxDepth.accumulateAndGet(exec.getQueue().size(), Math::max);
            }
            latch.await(120, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            exec.shutdownNow();
        }
        double drainS = Math.max(1e-6, (System.nanoTime() - start) / 1e9);
        double cps = completed.get() / drainS;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("burst_calls", burstCalls);
        out.put("queue_capacity", queueCap);
        out.put("max_queue_depth", maxDepth.get());
        out.put("completed", completed.get());
        out.put("ledger_delta", engine.ledger().size() - ledgerBefore);
        out.put("dropped", burstCalls - completed.get());
        out.put("drain_s", round3(drainS));
        out.put("calls_per_s", round1(cps));
        out.put("headroom_vs_50cps_peak", round1(cps / 50.0));
        return out;
    }

    private static Map<String, Object> verifyParity(
            List<GeneratedCall> sample, PolicyStore policyStore, SemanticClassifier semantic) {
        AuditEngine engine = new AuditEngine(policyStore, semantic);
        CompiledPolicy policy = policyStore.current();
        int mismatches = 0;
        for (GeneratedCall gc : sample) {
            AuditVerdict batch = engine.audit(gc.transcript(), false);
            CallSession sess = new CallSession(gc.transcript(), policy, semantic, false, false);
            for (Utterance u : gc.transcript().utterances()) {
                sess.feed(u);
            }
            AuditVerdict stream = sess.finalizeSession();
            if (batch.action() != stream.action()
                    || batch.maxSeverity() != stream.maxSeverity()
                    || !java.util.Objects.equals(batch.haltedAtIdx(), stream.haltedAtIdx())
                    || batch.violations().size() != stream.violations().size()) {
                mismatches++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("calls", sample.size());
        out.put("mismatches", mismatches);
        return out;
    }

    private static Map<String, Object> evaluateCalibration(SemanticClassifier semantic) {
        List<SemanticSampleTemplate> calSamples = new ArrayList<>();
        for (SemanticSampleTemplate t : Phrasebank.semanticTemplates()) {
            if (t.fold() == 1) {
                calSamples.add(t);
            }
        }
        int correct = 0;
        int[][] binCounts = new int[5][2]; // [correct, total]
        double[] binConfSum = new double[5];

        for (SemanticSampleTemplate t : calSamples) {
            var norm = TextNormalizer.normalize(t.text());
            var pred = semantic.predict(t.speaker(), norm.lex());
            boolean hit = pred.topLabel().equals(t.label());
            if (hit) {
                correct++;
            }
            int b = Math.min(4, Math.max(0, (int) (pred.topProb() * 5.0)));
            binCounts[b][1]++;
            if (hit) {
                binCounts[b][0]++;
            }
            binConfSum[b] += pred.topProb();
        }
        int total = Math.max(1, calSamples.size());
        double ece = 0.0;
        List<Map<String, Object>> bins = new ArrayList<>();
        for (int b = 0; b < 5; b++) {
            int n = binCounts[b][1];
            double meanConf = n == 0 ? 0.0 : binConfSum[b] / n;
            double acc = n == 0 ? 0.0 : (double) binCounts[b][0] / n;
            if (n > 0) {
                ece += ((double) n / total) * Math.abs(acc - meanConf);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("bin", String.format("%.1f–%.1f", b * 0.2, (b + 1) * 0.2));
            row.put("n", n);
            row.put("mean_confidence", round4(meanConf));
            row.put("accuracy", round4(acc));
            bins.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("samples", calSamples.size());
        out.put("top1_accuracy", round4((double) correct / total));
        out.put("ece", round4(ece));
        out.put("reliability", bins);
        return out;
    }

    private static Map<String, Object> runTamperCheck(
            List<GeneratedCall> sample, PolicyStore policyStore, SemanticClassifier semantic) {
        AuditEngine engine = new AuditEngine(policyStore, semantic);
        for (GeneratedCall gc : sample) {
            engine.audit(gc.transcript(), true);
        }
        List<LedgerEntry> orig = new ArrayList<>(engine.ledger().entriesSnapshot());
        int mid = orig.size() / 2;
        LedgerEntry target = orig.get(mid);
        Action forged = target.action() == Action.HALT ? Action.PASS : Action.HALT;
        orig.set(mid, new LedgerEntry(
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
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entries", orig.size());
        out.put("tampered_seq", mid);
        out.put("detected", !check.ok());
        out.put("first_bad_seq", check.brokenAtSeq());
        return out;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    private static double round4(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }
}
