package com.vachan.auditor.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Objects;

/** Single spoken turn within a call transcript. */
public record Utterance(
        @JsonProperty("idx") int idx,
        @JsonProperty("speaker") Speaker speaker,
        @JsonProperty("text") String text,
        @JsonProperty("t_offset_ms") int tOffsetMs,
        @JsonProperty("channel_confidence") double channelConfidence
) {
    /** Ingest is strict, as in the original schema (extra = forbid): an unknown field is a 422, not silently dropped. */
    @JsonAnySetter
    void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("unknown field: " + field);
    }

    public static final int MAX_TEXT_LENGTH = 10_000;

    public Utterance {
        if (idx < 0) {
            throw new IllegalArgumentException("utterance idx must be >= 0");
        }
        Objects.requireNonNull(speaker, "speaker must not be null");
        Objects.requireNonNull(text, "text must not be null");
        if (text.length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("utterance text exceeds max length " + MAX_TEXT_LENGTH);
        }
        if (tOffsetMs < 0) {
            throw new IllegalArgumentException("t_offset_ms must be >= 0");
        }
        if (Double.isNaN(channelConfidence) || channelConfidence < 0.0 || channelConfidence > 1.0) {
            throw new IllegalArgumentException("channel_confidence must be between 0.0 and 1.0");
        }
    }

    @JsonCreator
    public static Utterance create(
            @JsonProperty("idx") Integer idx,
            @JsonProperty("speaker") Speaker speaker,
            @JsonProperty("text") String text,
            @JsonProperty("t_offset_ms") Integer tOffsetMs,
            @JsonProperty("channel_confidence") Double channelConfidence
    ) {
        if (idx == null) {
            throw new IllegalArgumentException("idx is required");
        }
        if (tOffsetMs == null) {
            throw new IllegalArgumentException("t_offset_ms is required");
        }
        return new Utterance(
                idx,
                speaker,
                text,
                tOffsetMs,
                channelConfidence != null ? channelConfidence : 1.0
        );
    }
}
