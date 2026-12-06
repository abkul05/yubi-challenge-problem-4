package com.vachan.auditor.engine;

import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.LedgerEntry;
import com.vachan.auditor.model.Severity;
import com.vachan.auditor.model.Tier;
import com.vachan.auditor.model.Utterance;
import com.vachan.auditor.model.Violation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Top-level real-time compliance audit engine orchestrating policy, Tier-1, FSM,
 * Tier-2 semantic classification, hash-chained audit ledger, circuit breaker, and metrics.
 */
public final class AuditEngine {
    public static final int MAX_OPEN_SESSIONS = 10_000;

    private final PolicyStore policyStore;
    private final SemanticClassifier semantic;
    private final AuditLedger ledger;
    private final AgentCircuitBreaker breaker;
    private final EngineMetrics metrics;
    private final ConcurrentHashMap<String, CallSession> openSessions = new ConcurrentHashMap<>();

    public AuditEngine(PolicyStore policyStore, SemanticClassifier semantic) {
        this.policyStore = policyStore;
        this.semantic = semantic;
        this.ledger = new AuditLedger("vachan-live");
        this.breaker = new AgentCircuitBreaker();
        this.metrics = new EngineMetrics();
    }

    public PolicyStore policyStore() {
        return policyStore;
    }

    public SemanticClassifier semantic() {
        return semantic;
    }

    public AuditLedger ledger() {
        return ledger;
    }

    public AgentCircuitBreaker breaker() {
        return breaker;
    }

    public EngineMetrics metrics() {
        return metrics;
    }

    public AuditVerdict audit(CallTranscript call) {
        return audit(call, true);
    }

    /**
     * Audits a validated transcript. Fail-closed: an internal error never yields PASS; the call is
     * recorded as {@value #ENGINE_FAILURE_RULE} with ESCALATE and still gets its one ledger entry.
     */
    public AuditVerdict audit(CallTranscript call, boolean commitToLedger) {
        policyStore.maybeReload();
        CompiledPolicy policy = policyStore.current();
        boolean preTripped = breaker.isTripped(call.agentId());
        AuditVerdict base;
        try {
            CallSession session = new CallSession(call, policy, semantic, false, preTripped);
            for (Utterance u : call.utterances()) {
                session.feed(u);
            }
            base = session.finalizeSession();
        } catch (RuntimeException | StackOverflowError e) {
            base = failClosedVerdict(call, policy, preTripped, e);
        }
        return commit(base, policy, commitToLedger);
    }

    public CallSession openSession(CallTranscript header, boolean strictHalt) {
        if (openSessions.size() >= MAX_OPEN_SESSIONS) {
            throw new TooManySessionsException("Maximum open session capacity reached (" + MAX_OPEN_SESSIONS + ")");
        }
        policyStore.maybeReload();
        CompiledPolicy policy = policyStore.current();
        boolean preTripped = breaker.isTripped(header.agentId());
        CallSession session = new CallSession(header, policy, semantic, strictHalt, preTripped);
        if (openSessions.putIfAbsent(header.callId(), session) != null) {
            throw new DuplicateSessionException("Session already open: " + header.callId());
        }
        return session;
    }

    public CallSession getSession(String callId) {
        return openSessions.get(callId);
    }

    public boolean deleteSession(String callId) {
        return openSessions.remove(callId) != null;
    }

    public List<CallSession> listSessions() {
        return List.copyOf(openSessions.values());
    }

    public AuditVerdict closeSession(String callId) {
        CallSession session = openSessions.remove(callId);
        if (session == null) {
            return null;
        }
        AuditVerdict base;
        try {
            base = session.finalizeSession();
        } catch (RuntimeException | StackOverflowError e) {
            base = failClosedVerdict(session.header(), session.policy(), session.breakerAlreadyTripped(), e);
        }
        return commit(base, session.policy(), true);
    }

    /** Rule id recorded when the engine itself fails on a call. */
    public static final String ENGINE_FAILURE_RULE = "ENGINE_INTERNAL_FAILURE";

    private AuditVerdict failClosedVerdict(CallTranscript call, CompiledPolicy policy, boolean preTripped, Throwable e) {
        metrics.recordEngineFailure();
        List<Violation> violations = new ArrayList<>();
        Action action = Action.ESCALATE;
        Severity severity = Severity.HIGH;
        if (preTripped) {
            violations.add(CallSession.quarantineViolation(call.agentId(), null, 0));
            action = Action.HALT;
            severity = Severity.CRITICAL;
        }
        // Only the exception type is kept: its message could quote transcript text.
        violations.add(new Violation(ENGINE_FAILURE_RULE, Tier.TIER1_REGEX, "AUDIT_FAILURE", Severity.HIGH, Action.ESCALATE,
                null, 0, "", 1.0, Map.of("error", e.getClass().getSimpleName())));
        String digest;
        try {
            digest = AuditLedger.transcriptDigest(call);
        } catch (RuntimeException digestFailure) {
            digest = "";
        }
        return new AuditVerdict(call.callId(), call.agentId(), policy.policyId(), action, severity,
                call.utterances().size(), List.copyOf(violations), null, 1, digest, "", preTripped, List.of());
    }

    private AuditVerdict commit(AuditVerdict base, CompiledPolicy policy, boolean commit) {
        if (!commit) {
            return base;
        }
        // Only content findings feed the breaker; counting its own quarantine would keep it open forever.
        boolean hasCritical = base.violations().stream().anyMatch(
                v -> v.severity() == Severity.CRITICAL && !CallSession.QUARANTINE_CATEGORY.equals(v.category()));
        boolean postTripped = breaker.record(base.agentId(), hasCritical, policy);
        AuditVerdict withBreaker = new AuditVerdict(
                base.callId(),
                base.agentId(),
                base.policyId(),
                base.action(),
                base.maxSeverity(),
                base.utterancesAudited(),
                base.violations(),
                base.haltedAtIdx(),
                base.auditLatencyUs(),
                base.transcriptDigest(),
                "",
                base.breakerTripped() || postTripped,
                base.fsmMilestones()
        );
        LedgerEntry entry = ledger.append(withBreaker);
        AuditVerdict committed = withBreaker.withLedgerCommit(entry.seq(), entry.entryHash());
        metrics.record(committed);
        return committed;
    }

    public Map<String, Object> metricsSnapshot() {
        return metrics.snapshot();
    }

    public static final class DuplicateSessionException extends RuntimeException {
        public DuplicateSessionException(String msg) {
            super(msg);
        }
    }

    public static final class TooManySessionsException extends RuntimeException {
        public TooManySessionsException(String msg) {
            super(msg);
        }
    }
}
