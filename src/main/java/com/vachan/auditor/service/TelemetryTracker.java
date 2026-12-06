package com.vachan.auditor.service;

import com.vachan.auditor.engine.EngineMetrics;
import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.Violation;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rolling 60-second telemetry window, per-category/tier/agent counters,
 * and recent verdict table backing the real-time console overview.
 */
public final class TelemetryTracker {
    private static final int SERIES_SECONDS = 60;
    private static final int RECENT_LIMIT = 200;
    private static final DateTimeFormatter LABEL_FMT =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);

    public static final class AgentStats {
        public long calls;
        public long halt;
        public long escalate;
        public long flag;
        public long pass;
        public Action lastAction;
        public List<String> lastCategories = List.of();
    }

    private static final class SecBucket {
        final long epochSec;
        int calls;
        int pass;
        int flag;
        int escalate;
        int halt;
        final List<Integer> lats = new ArrayList<>();

        SecBucket(long epochSec) {
            this.epochSec = epochSec;
        }
    }

    private final long startedMs = System.currentTimeMillis();
    private final Deque<SecBucket> buckets = new ArrayDeque<>(SERIES_SECONDS + 2);
    private final Deque<Map<String, Object>> recent = new ArrayDeque<>(RECENT_LIMIT + 2);
    private final Map<String, Long> categoryCounts = new ConcurrentHashMap<>();
    private final Map<String, Long> tierCounts = new ConcurrentHashMap<>();
    private final Map<String, AgentStats> agentStats = new ConcurrentHashMap<>();

    public synchronized void record(AuditVerdict verdict) {
        long nowSec = Instant.now().getEpochSecond();
        SecBucket b = buckets.peekLast();
        if (b == null || b.epochSec != nowSec) {
            b = new SecBucket(nowSec);
            buckets.addLast(b);
            while (buckets.size() > SERIES_SECONDS) {
                buckets.removeFirst();
            }
        }
        b.calls++;
        switch (verdict.action()) {
            case PASS -> b.pass++;
            case FLAG -> b.flag++;
            case ESCALATE -> b.escalate++;
            case HALT -> b.halt++;
        }
        b.lats.add(verdict.auditLatencyUs());

        Set<String> cats = new LinkedHashSet<>();
        for (Violation v : verdict.violations()) {
            cats.add(v.category());
            categoryCounts.merge(v.category(), 1L, Long::sum);
            tierCounts.merge(v.tier().value(), 1L, Long::sum);
        }

        AgentStats st = agentStats.computeIfAbsent(verdict.agentId(), ignored -> new AgentStats());
        st.calls++;
        switch (verdict.action()) {
            case PASS -> st.pass++;
            case FLAG -> st.flag++;
            case ESCALATE -> st.escalate++;
            case HALT -> st.halt++;
        }
        st.lastAction = verdict.action();
        st.lastCategories = List.copyOf(cats);

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("call_id", verdict.callId());
        row.put("agent_id", verdict.agentId());
        row.put("action", verdict.action().name());
        row.put("categories", List.copyOf(cats));
        row.put("latency_us", verdict.auditLatencyUs());
        row.put("ledger_seq", verdict.ledgerSeq() == null ? 0 : verdict.ledgerSeq());
        recent.addFirst(row);
        while (recent.size() > RECENT_LIMIT) {
            recent.removeLast();
        }
    }

    public double uptimeSeconds() {
        return Math.max(0.1, (System.currentTimeMillis() - startedMs) / 1000.0);
    }

    public synchronized List<Map<String, Object>> seriesSnapshot() {
        long nowSec = Instant.now().getEpochSecond();
        Map<Long, SecBucket> bySec = new LinkedHashMap<>();
        for (SecBucket b : buckets) {
            bySec.put(b.epochSec, b);
        }
        List<Map<String, Object>> out = new ArrayList<>(SERIES_SECONDS);
        for (int offset = SERIES_SECONDS - 1; offset >= 0; offset--) {
            long sec = nowSec - offset;
            SecBucket b = bySec.get(sec);
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("ts", sec);
            point.put("label", LABEL_FMT.format(Instant.ofEpochSecond(sec)));
            if (b == null) {
                point.put("calls", 0);
                point.put("PASS", 0);
                point.put("FLAG", 0);
                point.put("ESCALATE", 0);
                point.put("HALT", 0);
                point.put("p50_us", 0.0);
                point.put("p95_us", 0.0);
                point.put("p99_us", 0.0);
            } else {
                int[] arr = b.lats.stream().mapToInt(Integer::intValue).toArray();
                Arrays.sort(arr);
                point.put("calls", b.calls);
                point.put("PASS", b.pass);
                point.put("FLAG", b.flag);
                point.put("ESCALATE", b.escalate);
                point.put("HALT", b.halt);
                point.put("p50_us", round2(EngineMetrics.percentile(arr, 50.0)));
                point.put("p95_us", round2(EngineMetrics.percentile(arr, 95.0)));
                point.put("p99_us", round2(EngineMetrics.percentile(arr, 99.0)));
            }
            out.add(point);
        }
        return out;
    }

    public Map<String, Long> categoryCounts() {
        return Map.copyOf(categoryCounts);
    }

    public Map<String, Long> tierCounts() {
        return Map.copyOf(tierCounts);
    }

    public AgentStats agentStats(String agentId) {
        return agentStats.get(agentId);
    }

    public synchronized List<Map<String, Object>> recentRows(int limit, String actionFilter, String qFilter) {
        String act = actionFilter == null ? "" : actionFilter.trim().toUpperCase();
        String q = qFilter == null ? "" : qFilter.trim().toLowerCase();
        List<Map<String, Object>> out = new ArrayList<>(limit);
        for (Map<String, Object> row : recent) {
            if (!act.isEmpty() && !act.equals(row.get("action"))) {
                continue;
            }
            if (!q.isEmpty()) {
                String cid = String.valueOf(row.get("call_id")).toLowerCase();
                String aid = String.valueOf(row.get("agent_id")).toLowerCase();
                String cats = String.valueOf(row.get("categories")).toLowerCase();
                if (!cid.contains(q) && !aid.contains(q) && !cats.contains(q)) {
                    continue;
                }
            }
            out.add(row);
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
