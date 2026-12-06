package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Hash-chained immutable ledger entry committing a call verdict. */
public record LedgerEntry(
        @JsonProperty("seq") int seq,
        @JsonProperty("timestamp_ns") long timestampNs,
        @JsonProperty("call_id") String callId,
        @JsonProperty("agent_id") String agentId,
        @JsonProperty("policy_id") String policyId,
        @JsonProperty("action") Action action,
        @JsonProperty("max_severity") Severity maxSeverity,
        @JsonProperty("violation_count") int violationCount,
        @JsonProperty("transcript_digest") String transcriptDigest,
        @JsonProperty("prev_hash") String prevHash,
        @JsonProperty("entry_hash") String entryHash
) {
}
