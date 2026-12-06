package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Single policy or safety breach detected during an audit. */
public record Violation(
        @JsonProperty("rule_id") String ruleId,
        @JsonProperty("tier") Tier tier,
        @JsonProperty("category") String category,
        @JsonProperty("severity") Severity severity,
        @JsonProperty("action") Action action,
        @JsonProperty("utterance_idx") Integer utteranceIdx,
        @JsonProperty("t_offset_ms") int tOffsetMs,
        @JsonProperty("speaker") String speaker,
        @JsonProperty("evidence") String evidence,
        @JsonProperty("evidence_redacted") String evidenceRedacted,
        @JsonProperty("detail") String detail,
        @JsonProperty("confidence") double confidence,
        @JsonProperty("deterministic") boolean deterministic,
        @JsonProperty("details") Map<String, Object> details
) {
    public Violation(
            String ruleId,
            Tier tier,
            String category,
            Severity severity,
            Action action,
            Integer utteranceIdx,
            int tOffsetMs,
            String evidenceRedacted,
            double confidence,
            Map<String, Object> details
    ) {
        this(
                ruleId,
                tier,
                category,
                severity,
                action,
                utteranceIdx,
                tOffsetMs,
                null,
                evidenceRedacted,
                evidenceRedacted,
                summarize(details),
                confidence,
                tier != Tier.TIER2_SEMANTIC,
                details
        );
    }

    public Violation {
        Objects.requireNonNull(ruleId, "rule_id must not be null");
        Objects.requireNonNull(tier, "tier must not be null");
        Objects.requireNonNull(category, "category must not be null");
        Objects.requireNonNull(severity, "severity must not be null");
        Objects.requireNonNull(action, "action must not be null");
        evidenceRedacted = evidenceRedacted != null ? evidenceRedacted : "";
        evidence = evidence != null ? evidence : evidenceRedacted;
        details = details == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(details));
        detail = detail != null ? detail : summarize(details);
    }

    public Violation withSpeaker(Speaker sp) {
        return new Violation(
                ruleId,
                tier,
                category,
                severity,
                action,
                utteranceIdx,
                tOffsetMs,
                sp == null ? null : sp.value(),
                evidence,
                evidenceRedacted,
                detail,
                confidence,
                deterministic,
                details
        );
    }

    private static String summarize(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (var e : details.entrySet()) {
            if (!sb.isEmpty()) {
                sb.append(", ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }
}
