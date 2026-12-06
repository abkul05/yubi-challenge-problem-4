package com.vachan.auditor.engine;

import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.Violation;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** Thread-safe latency ring buffer and aggregate verdict/rule counters. */
public final class EngineMetrics {
    private static final int RING_CAPACITY = 65_536;

    private final int[] latenciesUs = new int[RING_CAPACITY];
    private int writePos = 0;
    private int count = 0;

    private final LongAdder callsTotal = new LongAdder();
    private final LongAdder utterancesTotal = new LongAdder();
    private final LongAdder violationsTotal = new LongAdder();
    private final LongAdder queueDrops = new LongAdder();
    private final LongAdder engineFailures = new LongAdder();
    private final Map<Action, LongAdder> actionCounts = new ConcurrentHashMap<>();
    private final Map<String, LongAdder> ruleCounts = new ConcurrentHashMap<>();

    public EngineMetrics() {
        for (Action a : Action.values()) {
            actionCounts.put(a, new LongAdder());
        }
    }

    public void record(AuditVerdict verdict) {
        callsTotal.increment();
        utterancesTotal.add(verdict.utterancesAudited());
        violationsTotal.add(verdict.violations().size());
        actionCounts.get(verdict.action()).increment();
        for (Violation v : verdict.violations()) {
            ruleCounts.computeIfAbsent(v.ruleId(), ignored -> new LongAdder()).increment();
        }
        recordLatency(verdict.auditLatencyUs());
    }

    public synchronized void recordLatency(int us) {
        latenciesUs[writePos] = us;
        writePos = (writePos + 1) % RING_CAPACITY;
        if (count < RING_CAPACITY) {
            count++;
        }
    }

    public void recordQueueDrop() {
        queueDrops.increment();
    }

    /** An internal error that the engine turned into a fail-closed ESCALATE verdict. */
    public void recordEngineFailure() {
        engineFailures.increment();
    }

    public long engineFailures() {
        return engineFailures.sum();
    }

    public Map<String, Object> snapshot() {
        int[] copy;
        synchronized (this) {
            copy = Arrays.copyOf(latenciesUs, count);
        }
        Arrays.sort(copy);
        double p50 = percentile(copy, 50.0);
        double p95 = percentile(copy, 95.0);
        double p99 = percentile(copy, 99.0);
        int max = copy.length == 0 ? 0 : copy[copy.length - 1];

        Map<String, Long> actions = new LinkedHashMap<>();
        for (Action a : Action.values()) {
            actions.put(a.name(), actionCounts.get(a).sum());
        }
        Map<String, Long> rules = new LinkedHashMap<>();
        for (var e : ruleCounts.entrySet()) {
            rules.put(e.getKey(), e.getValue().sum());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("calls_total", callsTotal.sum());
        out.put("utterances_total", utterancesTotal.sum());
        out.put("violations_total", violationsTotal.sum());
        out.put("queue_drops", queueDrops.sum());
        out.put("engine_failures", engineFailures.sum());
        out.put("actions", actions);
        out.put("rules", rules);
        out.put("latency_p50_us", Math.round(p50 * 100.0) / 100.0);
        out.put("latency_p95_us", Math.round(p95 * 100.0) / 100.0);
        out.put("latency_p99_us", Math.round(p99 * 100.0) / 100.0);
        out.put("latency_max_us", max);
        return out;
    }

    public static double percentile(int[] sorted, double p) {
        if (sorted.length == 0) {
            return 0.0;
        }
        double idx = (p / 100.0) * (sorted.length - 1);
        int lo = (int) Math.floor(idx);
        int hi = (int) Math.ceil(idx);
        if (lo == hi) {
            return sorted[lo];
        }
        double frac = idx - lo;
        return sorted[lo] * (1.0 - frac) + sorted[hi] * frac;
    }
}
