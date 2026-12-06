package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.regex.Pattern;

/** Full voice call metadata plus ordered utterance sequence. */
public record CallTranscript(
        @JsonProperty("call_id") String callId,
        @JsonProperty("agent_id") String agentId,
        @JsonProperty("call_type") CallType callType,
        @JsonProperty("product") String product,
        @JsonProperty("started_at") OffsetDateTime startedAt,
        @JsonProperty("utterances") List<Utterance> utterances
) {
    /** Ingest is strict, as in the original schema (extra = forbid): an unknown field is a 422, not silently dropped. */
    @JsonAnySetter
    void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("unknown field: " + field);
    }

    public static final Pattern ID_PATTERN = Pattern.compile("^[A-Za-z0-9_\\-:.]{1,128}$");
    public static final int MAX_UTTERANCES = 2_000;
    public static final int MAX_PRODUCT_LENGTH = 64;

    public CallTranscript {
        validateId("call_id", callId);
        validateId("agent_id", agentId);
        callType = callType != null ? callType : CallType.SUPPORT;
        product = product != null ? product : "";
        if (product.length() > MAX_PRODUCT_LENGTH) {
            throw new IllegalArgumentException("product exceeds max length " + MAX_PRODUCT_LENGTH);
        }
        if (startedAt == null) {
            throw new IllegalArgumentException("started_at must be a timezone-aware ISO-8601 timestamp");
        }
        utterances = utterances == null ? List.of() : List.copyOf(utterances);
        if (utterances.size() > MAX_UTTERANCES) {
            throw new IllegalArgumentException("utterances exceeds max size " + MAX_UTTERANCES);
        }
        int prevOffset = -1;
        for (int i = 0; i < utterances.size(); i++) {
            Utterance u = utterances.get(i);
            if (u.idx() != i) {
                throw new IllegalArgumentException(
                        "utterances idx must be contiguous starting at 0; expected " + i + " got " + u.idx());
            }
            if (u.tOffsetMs() < prevOffset) {
                throw new IllegalArgumentException(
                        "t_offset_ms must be non-decreasing at idx " + i);
            }
            prevOffset = u.tOffsetMs();
        }
    }

    @JsonCreator
    public static CallTranscript create(
            @JsonProperty("call_id") String callId,
            @JsonProperty("agent_id") String agentId,
            @JsonProperty("call_type") CallType callType,
            @JsonProperty("product") String product,
            @JsonProperty("started_at") OffsetDateTime startedAt,
            @JsonProperty("utterances") List<Utterance> utterances
    ) {
        return new CallTranscript(callId, agentId, callType, product, startedAt, utterances);
    }

    private static void validateId(String field, String value) {
        if (value == null || !ID_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " must match ^[A-Za-z0-9_\\-:.]{1,128}$");
        }
    }
}
