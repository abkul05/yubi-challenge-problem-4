package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** Ordered violation severity levels. */
public enum Severity {
    INFO(0),
    LOW(1),
    MEDIUM(2),
    HIGH(3),
    CRITICAL(4);

    private final int code;

    Severity(int code) {
        this.code = code;
    }

    @JsonValue
    public int code() {
        return code;
    }

    public static Severity max(Severity a, Severity b) {
        return a.code >= b.code ? a : b;
    }

    @JsonCreator
    public static Severity from(Object raw) {
        if (raw == null) {
            throw new IllegalArgumentException("severity must not be null");
        }
        if (raw instanceof Number n) {
            int code = n.intValue();
            for (Severity s : values()) {
                if (s.code == code) {
                    return s;
                }
            }
        } else {
            String text = raw.toString().trim().toUpperCase(Locale.ROOT);
            for (Severity s : values()) {
                if (s.name().equals(text) || Integer.toString(s.code).equals(text)) {
                    return s;
                }
            }
        }
        throw new IllegalArgumentException("Invalid severity: " + raw);
    }
}
