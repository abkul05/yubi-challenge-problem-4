package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** Detection engine tier that emitted a violation. */
public enum Tier {
    TIER1_REGEX("tier1_regex"),
    TIER1_FSM("tier1_fsm"),
    TIER2_SEMANTIC("tier2_semantic"),
    /** Not a detector: the agent build's circuit breaker was OPEN when the call started. */
    BREAKER("breaker");

    private final String value;

    Tier(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static Tier from(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("tier must not be null");
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        for (Tier t : values()) {
            if (t.value.equals(norm) || t.name().toLowerCase(Locale.ROOT).equals(norm)) {
                return t;
            }
        }
        throw new IllegalArgumentException("Invalid tier: " + raw);
    }
}
