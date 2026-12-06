package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** Final aggregated compliance verdict for an entire voice call. */
public record AuditVerdict(
        @JsonProperty("call_id") String callId,
        @JsonProperty("agent_id") String agentId,
        @JsonProperty("policy_id") String policyId,
        @JsonProperty("policy_version") String policyVersion,
        @JsonProperty("action") Action action,
        @JsonProperty("max_severity") Severity maxSeverity,
        @JsonProperty("utterances_audited") int utterancesAudited,
        @JsonProperty("violations") List<Violation> violations,
        @JsonProperty("halted_at_idx") Integer haltedAtIdx,
        @JsonProperty("audit_latency_us") int auditLatencyUs,
        @JsonProperty("latency_us") int latencyUs,
        @JsonProperty("transcript_digest") String transcriptDigest,
        @JsonProperty("verdict_hash") String verdictHash,
        @JsonProperty("ledger_seq") Integer ledgerSeq,
        @JsonProperty("ledger_hash") String ledgerHash,
        @JsonProperty("breaker_tripped") boolean breakerTripped,
        @JsonProperty("fsm_milestones") List<String> fsmMilestones
) {
    public AuditVerdict(
            String callId,
            String agentId,
            String policyId,
            Action action,
            Severity maxSeverity,
            int utterancesAudited,
            List<Violation> violations,
            Integer haltedAtIdx,
            int auditLatencyUs,
            String transcriptDigest,
            String verdictHash,
            boolean breakerTripped,
            List<String> fsmMilestones
    ) {
        this(
                callId,
                agentId,
                policyId,
                policyId,
                action,
                maxSeverity,
                utterancesAudited,
                violations,
                haltedAtIdx,
                auditLatencyUs,
                auditLatencyUs,
                transcriptDigest,
                verdictHash,
                null,
                verdictHash.isEmpty() ? null : verdictHash,
                breakerTripped,
                fsmMilestones
        );
    }

    public AuditVerdict {
        violations = violations == null ? List.of() : List.copyOf(violations);
        fsmMilestones = fsmMilestones == null ? List.of() : List.copyOf(fsmMilestones);
    }

    public AuditVerdict withLedgerCommit(int seq, String hash) {
        return new AuditVerdict(
                callId,
                agentId,
                policyId,
                policyVersion,
                action,
                maxSeverity,
                utterancesAudited,
                violations,
                haltedAtIdx,
                auditLatencyUs,
                latencyUs,
                transcriptDigest,
                hash,
                seq,
                hash,
                breakerTripped,
                fsmMilestones
        );
    }
}
