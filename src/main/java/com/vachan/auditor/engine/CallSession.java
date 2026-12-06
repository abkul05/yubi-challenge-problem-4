package com.vachan.auditor.engine;

import com.vachan.auditor.engine.FlowVerifier.FsmState;
import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import com.vachan.auditor.engine.PolicyModels.SemanticLabelDoc;
import com.vachan.auditor.engine.SemanticClassifier.Prediction;
import com.vachan.auditor.engine.TextNormalizer.NormalizedText;
import com.vachan.auditor.engine.Tier1Scanner.ScanOutcome;
import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.Severity;
import com.vachan.auditor.model.Speaker;
import com.vachan.auditor.model.StreamDecision;
import com.vachan.auditor.model.Tier;
import com.vachan.auditor.model.Utterance;
import com.vachan.auditor.model.Violation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stateful streaming & batch call session holding FSM milestones, split-turn customer context,
 * accumulated violations (with deterministic-over-ML category fusion), and latency accounting.
 */
public final class CallSession {
    private final CallTranscript header;
    private final CompiledPolicy policy;
    private final SemanticClassifier semantic;
    private final boolean strictHalt;
    private final boolean breakerAlreadyTripped;

    private final FsmState fsmState = new FsmState();
    private final List<Utterance> fedUtterances = new ArrayList<>();
    private final Deque<String> recentCustomerNorms = new ArrayDeque<>();
    private final Map<String, Violation> fusedByKey = new LinkedHashMap<>();

    private Action overallAction = Action.PASS;
    private Severity maxSeverity = Severity.INFO;
    private boolean quarantineAdded = false;
    private Integer haltedAtIdx;
    private long accumulatedLatencyNs = 0L;
    private boolean finalized = false;

    public CallSession(
            CallTranscript header,
            CompiledPolicy policy,
            SemanticClassifier semantic,
            boolean strictHalt,
            boolean breakerAlreadyTripped
    ) {
        this.header = header;
        this.policy = policy;
        this.semantic = semantic;
        this.strictHalt = strictHalt;
        this.breakerAlreadyTripped = breakerAlreadyTripped;
    }

    public String callId() {
        return header.callId();
    }

    public String agentId() {
        return header.agentId();
    }

    public CallTranscript header() {
        return header;
    }

    public CompiledPolicy policy() {
        return policy;
    }

    public boolean strictHalt() {
        return strictHalt;
    }

    public boolean breakerAlreadyTripped() {
        return breakerAlreadyTripped;
    }

    public Integer haltedAtIdx() {
        return haltedAtIdx;
    }

    public Action overallAction() {
        return overallAction;
    }

    public FsmState fsmState() {
        return fsmState;
    }

    public List<Utterance> fedUtterances() {
        return List.copyOf(fedUtterances);
    }

    public List<Violation> violations() {
        return List.copyOf(fusedByKey.values());
    }

    public synchronized StreamDecision feed(Utterance u) {
        long t0 = System.nanoTime();
        if (u.idx() != fedUtterances.size()) {
            throw new IllegalArgumentException(
                    "Expected utterance idx " + fedUtterances.size() + " got " + u.idx());
        }
        fedUtterances.add(u);

        NormalizedText norm = TextNormalizer.normalize(u.text());
        ScanOutcome t1 = Tier1Scanner.scanUtterance(u, norm, header.product(), policy);
        List<Violation> fsmHits = FlowVerifier.step(fsmState, u, norm.lex(), t1.rateQuotedDetected(), policy);
        List<Violation> semHits = evaluateSemantic(u, norm.lex());

        List<Violation> turnAdded = new ArrayList<>();
        Action turnAction = Action.PASS;
        // An agent build whose breaker was OPEN when the call started is quarantined:
        // the first turn halts, whatever was said.
        if (breakerAlreadyTripped && !quarantineAdded) {
            quarantineAdded = true;
            Violation q = quarantineViolation(u.idx(), u.tOffsetMs());
            if (addFused(q)) {
                turnAdded.add(q);
            }
            turnAction = Action.HALT;
        }
        for (Violation v : t1.violations()) {
            if (addFused(v)) {
                turnAdded.add(v);
            }
            turnAction = Action.max(turnAction, v.action());
        }
        for (Violation v : fsmHits) {
            if (addFused(v)) {
                turnAdded.add(v);
            }
            turnAction = Action.max(turnAction, v.action());
        }
        for (Violation v : semHits) {
            if (addFused(v)) {
                turnAdded.add(v);
            }
            turnAction = Action.max(turnAction, v.action());
        }

        if (turnAction == Action.HALT && haltedAtIdx == null) {
            haltedAtIdx = u.idx();
        }
        long elapsed = System.nanoTime() - t0;
        accumulatedLatencyNs += elapsed;
        int latUs = (int) Math.max(1L, elapsed / 1_000L);

        return new StreamDecision(
                header.callId(),
                u.idx(),
                turnAction,
                turnAdded,
                haltedAtIdx != null,
                breakerAlreadyTripped,
                latUs
        );
    }

    public synchronized AuditVerdict finalizeSession() {
        if (!finalized) {
            long t0 = System.nanoTime();
            CallTranscript fullCall = new CallTranscript(
                    header.callId(),
                    header.agentId(),
                    header.callType(),
                    header.product(),
                    header.startedAt(),
                    fedUtterances
            );
            for (Violation v : Tier1Scanner.scanCallLevel(fullCall, policy)) {
                addFused(v);
            }
            for (Violation v : FlowVerifier.finalizeFlow(fsmState, policy)) {
                addFused(v);
            }
            if (breakerAlreadyTripped && !quarantineAdded) {
                quarantineAdded = true; // a quarantined call with no turns
                addFused(quarantineViolation(null, 0));
            }
            accumulatedLatencyNs += (System.nanoTime() - t0);
            finalized = true;
        }
        CallTranscript fullCall = new CallTranscript(
                header.callId(),
                header.agentId(),
                header.callType(),
                header.product(),
                header.startedAt(),
                fedUtterances
        );
        String digest = AuditLedger.transcriptDigest(fullCall);
        return new AuditVerdict(
                header.callId(),
                header.agentId(),
                policy.policyId(),
                overallAction,
                maxSeverity,
                fedUtterances.size(),
                List.copyOf(fusedByKey.values()),
                haltedAtIdx,
                (int) Math.max(1L, accumulatedLatencyNs / 1_000L),
                digest,
                "",
                breakerAlreadyTripped,
                fsmState.activeMilestoneNames(policy)
        );
    }

    /** Category recorded when the agent's breaker is OPEN. Breaker state, not a content finding. */
    public static final String QUARANTINE_CATEGORY = "AGENT_QUARANTINED";

    private Violation quarantineViolation(Integer idx, int tOffsetMs) {
        return quarantineViolation(header.agentId(), idx, tOffsetMs);
    }

    static Violation quarantineViolation(String agentId, Integer idx, int tOffsetMs) {
        return new Violation(
                "BREAKER_AGENT_QUARANTINED",
                Tier.BREAKER,
                QUARANTINE_CATEGORY,
                Severity.CRITICAL,
                Action.HALT,
                idx,
                tOffsetMs,
                "",
                1.0,
                Map.of("agent_id", agentId, "breaker", "OPEN")
        );
    }

    private List<Violation> evaluateSemantic(Utterance u, String normLex) {
        if (semantic == null || normLex.isEmpty()) {
            return List.of();
        }
        String evalText = normLex;
        if (u.speaker() == Speaker.CUSTOMER) {
            recentCustomerNorms.addLast(normLex);
            int maxCtx = policy.doc().semantic().contextTurns();
            while (recentCustomerNorms.size() > maxCtx) {
                recentCustomerNorms.removeFirst();
            }
            evalText = String.join(" ", recentCustomerNorms);
        }

        Prediction pred = semantic.predict(u.speaker(), evalText);
        List<Violation> hits = new ArrayList<>();
        double mlHaltBar = policy.doc().enforcement().mlHaltConfidence();
        String redacted = TextNormalizer.redact(u.text());

        for (var e : policy.doc().semantic().labels().entrySet()) {
            String label = e.getKey();
            SemanticLabelDoc cfg = e.getValue();
            if (cfg.speaker() != u.speaker()) {
                continue;
            }
            double prob = pred.probabilities().getOrDefault(label, 0.0);
            double threshold = semantic.thresholdFor(label, cfg.threshold());
            if (prob < threshold) {
                continue;
            }
            boolean vetoed = Tier1Scanner.hasDisclaimerVeto(normLex, cfg.category(), policy);
            if (vetoed && prob < mlHaltBar) {
                continue;
            }
            Action action = Tier1Scanner.actionFor(cfg.severity());
            if (cfg.severity() == Severity.CRITICAL && prob < mlHaltBar) {
                // ML-only CRITICAL below halt bar escalates for human review instead of auto-halting
                action = Action.ESCALATE;
            }
            hits.add(new Violation(
                    "T2_" + label.toUpperCase(),
                    Tier.TIER2_SEMANTIC,
                    cfg.category(),
                    cfg.severity(),
                    action,
                    u.idx(),
                    u.tOffsetMs(),
                    redacted,
                    Math.round(prob * 10_000.0) / 10_000.0,
                    Map.of("label", label, "threshold", threshold, "disclaimer_veto", vetoed)
            ).withSpeaker(u.speaker()));
        }
        return hits;
    }

    /**
     * Fuses detections on the same {@code (utterance_idx, category)}, preferring
     * deterministic Tier-1 over ML Tier-2, then higher severity, then higher confidence.
     */
    private boolean addFused(Violation v) {
        String key = (v.utteranceIdx() == null ? "call" : v.utteranceIdx()) + "|" + v.category();
        Violation existing = fusedByKey.get(key);
        if (existing == null || prefers(v, existing)) {
            fusedByKey.put(key, v);
            recomputeAggregates();
            return true;
        }
        return false;
    }

    private void recomputeAggregates() {
        Action act = Action.PASS;
        Severity sev = Severity.INFO;
        for (Violation v : fusedByKey.values()) {
            act = Action.max(act, v.action());
            sev = Severity.max(sev, v.severity());
        }
        this.overallAction = act;
        this.maxSeverity = sev;
    }

    private static boolean prefers(Violation a, Violation b) {
        boolean aDet = a.tier() != Tier.TIER2_SEMANTIC;
        boolean bDet = b.tier() != Tier.TIER2_SEMANTIC;
        if (aDet != bDet) {
            return aDet;
        }
        if (a.severity().code() != b.severity().code()) {
            return a.severity().code() > b.severity().code();
        }
        return a.confidence() > b.confidence();
    }
}
