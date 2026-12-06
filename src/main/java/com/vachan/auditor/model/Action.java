package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** Enforcement actions ordered by strictness: PASS < FLAG < ESCALATE < HALT. */
public enum Action {
    PASS(0),
    FLAG(1),
    ESCALATE(2),
    HALT(3);

    private final int code;

    Action(int code) {
        this.code = code;
    }

    @JsonValue
    public int code() {
        return code;
    }

    public static Action max(Action a, Action b) {
        return a.code >= b.code ? a : b;
    }

    @JsonCreator
    public static Action from(Object raw) {
        if (raw == null) {
            throw new IllegalArgumentException("action must not be null");
        }
        if (raw instanceof Number n) {
            int code = n.intValue();
            for (Action a : values()) {
                if (a.code == code) {
                    return a;
                }
            }
        } else {
            String text = raw.toString().trim().toUpperCase(Locale.ROOT);
            if ("WARN".equals(text)) {
                return FLAG;
            }
            if ("REDACT".equals(text)) {
                return ESCALATE;
            }
            for (Action a : values()) {
                if (a.name().equals(text) || Integer.toString(a.code).equals(text)) {
                    return a;
                }
            }
        }
        throw new IllegalArgumentException("Invalid action: " + raw);
    }
}
