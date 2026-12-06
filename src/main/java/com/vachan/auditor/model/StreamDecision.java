package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** Per-turn real-time enforcement decision during a streaming session. */
public record StreamDecision(
        @JsonProperty("call_id") String callId,
        @JsonProperty("utterance_idx") int utteranceIdx,
        @JsonProperty("action") Action action,
        @JsonProperty("new_violations") List<Violation> newViolations,
        @JsonProperty("halted") boolean halted,
        @JsonProperty("session_halted") boolean sessionHalted,
        @JsonProperty("breaker_tripped") boolean breakerTripped,
        @JsonProperty("latency_us") int latencyUs
) {
    public StreamDecision(
            String callId,
            int utteranceIdx,
            Action action,
            List<Violation> newViolations,
            boolean halted,
            boolean breakerTripped,
            int latencyUs
    ) {
        this(callId, utteranceIdx, action, newViolations, halted, halted, breakerTripped, latencyUs);
    }

    public StreamDecision {
        newViolations = newViolations == null ? List.of() : List.copyOf(newViolations);
    }
}
