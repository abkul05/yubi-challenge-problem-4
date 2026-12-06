package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** Conversation speaker role. */
public enum Speaker {
    AGENT("agent"),
    CUSTOMER("customer"),
    SYSTEM("system");

    private final String value;

    Speaker(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static Speaker from(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("speaker must not be null");
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        for (Speaker s : values()) {
            if (s.value.equals(norm)) {
                return s;
            }
        }
        throw new IllegalArgumentException("Invalid speaker: " + raw);
    }
}
