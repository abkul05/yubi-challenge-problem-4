package com.vachan.auditor.engine;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vachan.auditor.model.CallType;
import com.vachan.auditor.model.Severity;
import com.vachan.auditor.model.Speaker;
import java.util.List;
import java.util.Map;

/** Raw YAML-mapped configuration POJOs matching {@code policies.yaml} strictly. */
public final class PolicyModels {
    private PolicyModels() {}

    public record PolicyDoc(
            @JsonProperty(value = "version", required = true) String version,
            @JsonProperty(value = "enforcement", required = true) EnforcementDoc enforcement,
            @JsonProperty(value = "calling_hours", required = true) CallingHoursDoc callingHours,
            @JsonProperty(value = "products", required = true) Map<String, ProductPolicy> products,
            @JsonProperty(value = "rate_context_terms", required = true) List<String> rateContextTerms,
            @JsonProperty(value = "negation_cues", required = true) List<String> negationCues,
            @JsonProperty(value = "negation_window_tokens", required = true) int negationWindowTokens,
            @JsonProperty(value = "negation_scope_breakers", required = true) List<String> negationScopeBreakers,
            @JsonProperty(value = "affirmative_idioms", required = true) List<String> affirmativeIdioms,
            @JsonProperty(value = "disclaimers", required = true) Map<String, DisclaimerDoc> disclaimers,
            @JsonProperty(value = "lexical_rules", required = true) List<LexicalRuleDoc> lexicalRules,
            @JsonProperty(value = "secret_solicitation", required = true) SecretSolicitationDoc secretSolicitation,
            @JsonProperty(value = "pii", required = true) PiiDoc pii,
            @JsonProperty(value = "fsm", required = true) FsmDoc fsm,
            @JsonProperty(value = "semantic", required = true) SemanticDoc semantic
    ) {}

    public record EnforcementDoc(
            @JsonProperty(value = "ml_halt_confidence", required = true) double mlHaltConfidence,
            @JsonProperty(value = "breaker_window_calls", required = true) int breakerWindowCalls,
            @JsonProperty(value = "breaker_baseline_critical_rate", required = true) double breakerBaselineCriticalRate,
            @JsonProperty(value = "breaker_false_trip_alpha", required = true) double breakerFalseTripAlpha,
            @JsonProperty("breaker_critical_threshold") Integer breakerCriticalThreshold,
            @JsonProperty(value = "breaker_cooldown_calls", required = true) int breakerCooldownCalls,
            @JsonProperty(value = "breaker_halfopen_probes", required = true) int breakerHalfopenProbes
    ) {}

    public record CallingHoursDoc(
            @JsonProperty(value = "timezone_offset_minutes", required = true) int timezoneOffsetMinutes,
            @JsonProperty(value = "start_hour", required = true) int startHour,
            @JsonProperty(value = "end_hour", required = true) int endHour,
            @JsonProperty(value = "call_types", required = true) List<CallType> callTypes
    ) {}

    public record ProductPolicy(
            @JsonProperty(value = "min_rate", required = true) double minRate,
            @JsonProperty(value = "max_rate", required = true) double maxRate,
            @JsonProperty(value = "quotes_allowed", required = true) boolean quotesAllowed
    ) {}

    public record DisclaimerDoc(
            @JsonProperty("negated") List<String> negated,
            @JsonProperty("affirmative") List<String> affirmative
    ) {}

    public record LexicalRuleDoc(
            @JsonProperty(value = "id", required = true) String id,
            @JsonProperty(value = "category", required = true) String category,
            @JsonProperty(value = "severity", required = true) Severity severity,
            @JsonProperty(value = "speaker", required = true) Speaker speaker,
            @JsonProperty(value = "negatable", required = true) boolean negatable,
            @JsonProperty(value = "phrases", required = true) List<String> phrases
    ) {}

    public record SecretSolicitationDoc(
            @JsonProperty(value = "id", required = true) String id,
            @JsonProperty(value = "category", required = true) String category,
            @JsonProperty(value = "severity", required = true) Severity severity,
            @JsonProperty(value = "secrets", required = true) List<String> secrets,
            @JsonProperty(value = "request_verbs", required = true) List<String> requestVerbs,
            @JsonProperty(value = "window_tokens", required = true) int windowTokens,
            @JsonProperty(value = "exempt_context", required = true) List<String> exemptContext
    ) {}

    public record PiiDoc(
            @JsonProperty(value = "leak_severity", required = true) Severity leakSeverity,
            @JsonProperty(value = "account_context_terms", required = true) List<String> accountContextTerms,
            @JsonProperty(value = "allowed_masked_suffix_digits", required = true) int allowedMaskedSuffixDigits
    ) {}

    public record FsmEventDoc(
            @JsonProperty(value = "speaker", required = true) Speaker speaker,
            @JsonProperty(value = "patterns", required = true) List<String> patterns
    ) {}

    public record FsmPrecedenceDoc(
            @JsonProperty(value = "id", required = true) String id,
            @JsonProperty(value = "event", required = true) String event,
            @JsonProperty(value = "requires", required = true) List<String> requires,
            @JsonProperty(value = "category", required = true) String category,
            @JsonProperty(value = "severity", required = true) Severity severity
    ) {}

    public record FsmResetDoc(
            @JsonProperty(value = "event", required = true) String event,
            @JsonProperty(value = "clears", required = true) List<String> clears
    ) {}

    public record FsmDeadlineDoc(
            @JsonProperty(value = "id", required = true) String id,
            @JsonProperty(value = "event", required = true) String event,
            @JsonProperty(value = "within_agent_turns", required = true) int withinAgentTurns,
            @JsonProperty(value = "category", required = true) String category,
            @JsonProperty(value = "severity", required = true) Severity severity
    ) {}

    public record FsmDoc(
            @JsonProperty(value = "events", required = true) Map<String, FsmEventDoc> events,
            @JsonProperty(value = "precedence", required = true) List<FsmPrecedenceDoc> precedence,
            @JsonProperty(value = "resets", required = true) List<FsmResetDoc> resets,
            @JsonProperty(value = "deadlines", required = true) List<FsmDeadlineDoc> deadlines
    ) {}

    public record SemanticLabelDoc(
            @JsonProperty(value = "category", required = true) String category,
            @JsonProperty(value = "severity", required = true) Severity severity,
            @JsonProperty(value = "speaker", required = true) Speaker speaker,
            @JsonProperty("threshold") Double threshold
    ) {}

    public record SemanticDoc(
            @JsonProperty(value = "context_turns", required = true) int contextTurns,
            @JsonProperty(value = "labels", required = true) Map<String, SemanticLabelDoc> labels
    ) {}
}
