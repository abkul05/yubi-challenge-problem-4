package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** Supported lending and customer call workflows. */
public enum CallType {
    SALES("sales"),
    COLLECTIONS("collections"),
    KYC("kyc"),
    SERVICE("service"),
    SUPPORT("support");

    private final String value;

    CallType(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static CallType from(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("call_type must not be null");
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        for (CallType t : values()) {
            if (t.value.equals(norm)) {
                return t;
            }
        }
        throw new IllegalArgumentException("Invalid call_type: " + raw);
    }
}
