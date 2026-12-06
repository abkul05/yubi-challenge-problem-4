package com.vachan.auditor.engine;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import com.vachan.auditor.engine.PolicyModels.DisclaimerDoc;
import com.vachan.auditor.engine.PolicyModels.EnforcementDoc;
import com.vachan.auditor.engine.PolicyModels.FsmDeadlineDoc;
import com.vachan.auditor.engine.PolicyModels.FsmEventDoc;
import com.vachan.auditor.engine.PolicyModels.FsmPrecedenceDoc;
import com.vachan.auditor.engine.PolicyModels.FsmResetDoc;
import com.vachan.auditor.engine.PolicyModels.LexicalRuleDoc;
import com.vachan.auditor.engine.PolicyModels.PolicyDoc;
import com.vachan.auditor.engine.PolicyModels.ProductPolicy;
import com.vachan.auditor.engine.PolicyModels.SemanticLabelDoc;
import com.vachan.auditor.model.CallType;
import com.vachan.auditor.model.Severity;
import com.vachan.auditor.model.Speaker;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Parses, validates, and compiles YAML policy documents into immutable regex/bitmask artifacts.
 */
public final class PolicyCompiler {
    private static final ObjectMapper YAML_MAPPER = YAMLMapper.builder()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true)
            .build();

    private PolicyCompiler() {}

    public record CompiledLexicalRule(
            String id,
            String category,
            Severity severity,
            Speaker speaker,
            boolean negatable,
            Pattern pattern
    ) {}

    public record CompiledDisclaimer(
            Pattern negatedPattern,
            Pattern affirmativePattern
    ) {}

    public record CompiledFsmEvent(
            String name,
            long bit,
            Speaker speaker,
            List<Pattern> patterns
    ) {}

    public record CompiledPrecedence(
            String id,
            String event,
            long eventBit,
            long requiresMask,
            List<String> requiredNames,
            String category,
            Severity severity
    ) {}

    public record CompiledReset(
            String event,
            long eventBit,
            long clearMask
    ) {}

    public record CompiledDeadline(
            String id,
            String event,
            long eventBit,
            int withinAgentTurns,
            String category,
            Severity severity
    ) {}

    public record CompiledPolicy(
            String policyId,
            String sha256,
            String rawYaml,
            PolicyDoc doc,
            int derivedBreakerThreshold,
            Set<CallType> callingHourTypes,
            Pattern rateContextPattern,
            Set<String> negationCues,
            Pattern negationScopeBreakerPattern,
            Pattern affirmativeIdiomPattern,
            Map<String, CompiledDisclaimer> disclaimers,
            List<CompiledLexicalRule> lexicalRules,
            Pattern secretVerbPattern,
            Pattern secretTargetPattern,
            Pattern secretExemptPattern,
            Pattern accountContextPattern,
            Map<String, CompiledFsmEvent> fsmEventsByName,
            Map<Speaker, List<CompiledFsmEvent>> fsmEventsBySpeaker,
            Map<Long, String> bitToEventName,
            List<CompiledPrecedence> fsmPrecedence,
            Map<Long, Long> fsmResetsByTriggerBit,
            List<CompiledDeadline> fsmDeadlines
    ) {
        public long fsmBit(String eventName) {
            CompiledFsmEvent ev = fsmEventsByName.get(eventName);
            return ev == null ? 0L : ev.bit();
        }
    }

    public static CompiledPolicy compile(String rawYaml) {
        if (rawYaml == null || rawYaml.isBlank()) {
            throw new IllegalArgumentException("Policy YAML must not be empty");
        }
        PolicyDoc doc;
        try {
            doc = YAML_MAPPER.readValue(rawYaml, PolicyDoc.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid policy YAML: " + e.getMessage(), e);
        }
        validateDoc(doc);

        String sha256 = sha256Hex(rawYaml.getBytes(StandardCharsets.UTF_8));
        String policyId = doc.version().trim() + "@" + sha256.substring(0, 12);

        EnforcementDoc enf = doc.enforcement();
        int breakerThreshold = enf.breakerCriticalThreshold() != null
                ? enf.breakerCriticalThreshold()
                : deriveBreakerThreshold(
                        enf.breakerWindowCalls(),
                        enf.breakerBaselineCriticalRate(),
                        enf.breakerFalseTripAlpha()
                );

        EnumSet<CallType> hourTypes = EnumSet.noneOf(CallType.class);
        hourTypes.addAll(doc.callingHours().callTypes());

        Pattern rateCtxPat = phraseTriePattern(doc.rateContextTerms());
        Set<String> negCues = Collections.unmodifiableSet(Set.copyOf(doc.negationCues()));
        Pattern breakerPat = phraseTriePattern(doc.negationScopeBreakers());
        Pattern idiomPat = phraseTriePattern(doc.affirmativeIdioms());

        Map<String, CompiledDisclaimer> compiledDisclaimers = new LinkedHashMap<>();
        if (doc.disclaimers() != null) {
            for (var e : doc.disclaimers().entrySet()) {
                DisclaimerDoc d = e.getValue();
                Pattern neg = phraseTriePattern(d.negated() == null ? List.of() : d.negated());
                Pattern aff = phraseTriePattern(d.affirmative() == null ? List.of() : d.affirmative());
                compiledDisclaimers.put(e.getKey(), new CompiledDisclaimer(neg, aff));
            }
        }

        List<CompiledLexicalRule> lexical = new ArrayList<>();
        for (LexicalRuleDoc r : doc.lexicalRules()) {
            lexical.add(new CompiledLexicalRule(
                    r.id(),
                    r.category(),
                    r.severity(),
                    r.speaker(),
                    r.negatable(),
                    phraseTriePattern(r.phrases())
            ));
        }

        Pattern verbPat = phraseTriePattern(doc.secretSolicitation().requestVerbs());
        Pattern secretPat = phraseTriePattern(doc.secretSolicitation().secrets());
        Pattern exemptPat = phraseTriePattern(doc.secretSolicitation().exemptContext());
        Pattern acctPat = phraseTriePattern(doc.pii().accountContextTerms());

        Map<String, CompiledFsmEvent> eventsByName = new LinkedHashMap<>();
        Map<Speaker, List<CompiledFsmEvent>> eventsBySpeaker = new LinkedHashMap<>();
        for (Speaker sp : Speaker.values()) {
            eventsBySpeaker.put(sp, new ArrayList<>());
        }
        Map<Long, String> bitToName = new HashMap<>();

        int bitIdx = 0;
        for (var e : doc.fsm().events().entrySet()) {
            long bit = 1L << bitIdx++;
            FsmEventDoc evDoc = e.getValue();
            List<Pattern> patterns = new ArrayList<>();
            for (String regex : evDoc.patterns()) {
                patterns.add(Pattern.compile(regex));
            }
            CompiledFsmEvent compiled = new CompiledFsmEvent(
                    e.getKey(),
                    bit,
                    evDoc.speaker(),
                    List.copyOf(patterns)
            );
            eventsByName.put(e.getKey(), compiled);
            eventsBySpeaker.get(evDoc.speaker()).add(compiled);
            bitToName.put(bit, e.getKey());
        }
        for (Speaker sp : Speaker.values()) {
            eventsBySpeaker.put(sp, List.copyOf(eventsBySpeaker.get(sp)));
        }

        List<CompiledPrecedence> precedence = new ArrayList<>();
        for (FsmPrecedenceDoc p : doc.fsm().precedence()) {
            long evBit = eventsByName.get(p.event()).bit();
            long reqMask = 0L;
            for (String req : p.requires()) {
                reqMask |= eventsByName.get(req).bit();
            }
            precedence.add(new CompiledPrecedence(
                    p.id(), p.event(), evBit, reqMask, List.copyOf(p.requires()), p.category(), p.severity()
            ));
        }

        Map<Long, Long> resetsByBit = new HashMap<>();
        for (FsmResetDoc r : doc.fsm().resets()) {
            long trigBit = eventsByName.get(r.event()).bit();
            long clearMask = 0L;
            for (String clr : r.clears()) {
                clearMask |= eventsByName.get(clr).bit();
            }
            resetsByBit.merge(trigBit, clearMask, (a, b) -> a | b);
        }

        List<CompiledDeadline> deadlines = new ArrayList<>();
        for (FsmDeadlineDoc d : doc.fsm().deadlines()) {
            deadlines.add(new CompiledDeadline(
                    d.id(),
                    d.event(),
                    eventsByName.get(d.event()).bit(),
                    d.withinAgentTurns(),
                    d.category(),
                    d.severity()
            ));
        }

        return new CompiledPolicy(
                policyId,
                sha256,
                rawYaml,
                doc,
                breakerThreshold,
                Collections.unmodifiableSet(hourTypes),
                rateCtxPat,
                negCues,
                breakerPat,
                idiomPat,
                Collections.unmodifiableMap(compiledDisclaimers),
                List.copyOf(lexical),
                verbPat,
                secretPat,
                exemptPat,
                acctPat,
                Collections.unmodifiableMap(eventsByName),
                Collections.unmodifiableMap(eventsBySpeaker),
                Collections.unmodifiableMap(bitToName),
                List.copyOf(precedence),
                Collections.unmodifiableMap(resetsByBit),
                List.copyOf(deadlines)
        );
    }

    private static void validateDoc(PolicyDoc doc) {
        if (doc.version() == null || doc.version().isBlank()) {
            throw new IllegalArgumentException("version must not be blank");
        }
        EnforcementDoc enf = doc.enforcement();
        if (enf.mlHaltConfidence() < 0.0 || enf.mlHaltConfidence() > 1.0) {
            throw new IllegalArgumentException("ml_halt_confidence must be in [0, 1]");
        }
        if (enf.breakerWindowCalls() < 1 || enf.breakerCooldownCalls() < 1 || enf.breakerHalfopenProbes() < 1) {
            throw new IllegalArgumentException("breaker window/cooldown/probes must be >= 1");
        }
        if (enf.breakerBaselineCriticalRate() <= 0.0 || enf.breakerBaselineCriticalRate() >= 1.0) {
            throw new IllegalArgumentException("breaker_baseline_critical_rate must be in (0, 1)");
        }
        if (enf.breakerFalseTripAlpha() <= 0.0 || enf.breakerFalseTripAlpha() > 1.0) {
            throw new IllegalArgumentException("breaker_false_trip_alpha must be in (0, 1]");
        }
        if (enf.breakerCriticalThreshold() != null && enf.breakerCriticalThreshold() < 1) {
            throw new IllegalArgumentException("breaker_critical_threshold must be >= 1");
        }

        var ch = doc.callingHours();
        if (ch.startHour() < 0 || ch.startHour() > 23 || ch.endHour() < 1 || ch.endHour() > 24 || ch.startHour() >= ch.endHour()) {
            throw new IllegalArgumentException("Invalid calling_hours window");
        }

        for (var e : doc.products().entrySet()) {
            ProductPolicy p = e.getValue();
            if (p.minRate() > p.maxRate()) {
                throw new IllegalArgumentException("Product " + e.getKey() + " has min_rate > max_rate");
            }
        }

        if (doc.negationWindowTokens() < 1) {
            throw new IllegalArgumentException("negation_window_tokens must be >= 1");
        }
        if (doc.secretSolicitation().windowTokens() < 1) {
            throw new IllegalArgumentException("secret_solicitation.window_tokens must be >= 1");
        }
        if (doc.pii().allowedMaskedSuffixDigits() < 0) {
            throw new IllegalArgumentException("allowed_masked_suffix_digits must be >= 0");
        }
        if (doc.semantic().contextTurns() < 1) {
            throw new IllegalArgumentException("semantic.context_turns must be >= 1");
        }
        for (var e : doc.semantic().labels().entrySet()) {
            SemanticLabelDoc l = e.getValue();
            if (l.threshold() != null && (l.threshold() < 0.0 || l.threshold() > 1.0)) {
                throw new IllegalArgumentException("semantic threshold out of [0,1] for " + e.getKey());
            }
        }

        Map<String, FsmEventDoc> events = doc.fsm().events();
        if (events.size() > 62) {
            throw new IllegalArgumentException("FSM supports at most 62 events");
        }
        for (var p : doc.fsm().precedence()) {
            if (!events.containsKey(p.event())) {
                throw new IllegalArgumentException("Unknown FSM event in precedence: " + p.event());
            }
            for (String req : p.requires()) {
                if (!events.containsKey(req)) {
                    throw new IllegalArgumentException("Unknown FSM requirement: " + req);
                }
            }
        }
        for (var r : doc.fsm().resets()) {
            if (!events.containsKey(r.event())) {
                throw new IllegalArgumentException("Unknown FSM reset event: " + r.event());
            }
            for (String clr : r.clears()) {
                if (!events.containsKey(clr)) {
                    throw new IllegalArgumentException("Unknown FSM clear target: " + clr);
                }
            }
        }
        for (var d : doc.fsm().deadlines()) {
            if (!events.containsKey(d.event())) {
                throw new IllegalArgumentException("Unknown FSM deadline event: " + d.event());
            }
            if (d.withinAgentTurns() < 1) {
                throw new IllegalArgumentException("Deadline within_agent_turns must be >= 1");
            }
        }
    }

    /**
     * Derives the smallest threshold {@code k} in {@code [1..n]} such that
     * {@code P(Binomial(n, p) >= k) <= alpha}.
     */
    public static int deriveBreakerThreshold(int n, double p, double alpha) {
        double[] logFact = new double[n + 1];
        for (int i = 1; i <= n; i++) {
            logFact[i] = logFact[i - 1] + Math.log(i);
        }
        double logP = Math.log(p);
        double logQ = Math.log(1.0 - p);
        double tail = 0.0;
        int bestK = n;
        for (int k = n; k >= 1; k--) {
            double logPmf = (logFact[n] - logFact[k] - logFact[n - k]) + k * logP + (n - k) * logQ;
            tail += Math.exp(logPmf);
            if (tail <= alpha) {
                bestK = k;
            } else {
                break;
            }
        }
        return Math.max(1, bestK);
    }

    /**
     * Compiles a list of plain phrases into a word-boundary-guarded compact trie regex.
     */
    public static Pattern phraseTriePattern(List<String> phrases) {
        if (phrases == null || phrases.isEmpty()) {
            return null;
        }
        TrieNode root = new TrieNode();
        boolean any = false;
        for (String raw : phrases) {
            if (raw != null && !raw.isEmpty()) {
                root.insert(raw);
                any = true;
            }
        }
        if (!any) {
            return null;
        }
        String regex = "(?<!\\w)" + root.toRegex() + "(?!\\w)";
        return Pattern.compile(regex);
    }

    private static final class TrieNode {
        final Map<Character, TrieNode> children = new TreeMap<>();
        boolean terminal;

        void insert(String s) {
            TrieNode cur = this;
            for (int i = 0; i < s.length(); i++) {
                cur = cur.children.computeIfAbsent(s.charAt(i), ignored -> new TrieNode());
            }
            cur.terminal = true;
        }

        String toRegex() {
            if (children.isEmpty()) {
                return "";
            }
            List<String> branches = new ArrayList<>(children.size());
            for (var e : children.entrySet()) {
                String ch = Pattern.quote(String.valueOf(e.getKey()));
                // Keep plain characters unquoted for compact readable regexes
                char raw = e.getKey();
                if ((raw >= 'a' && raw <= 'z') || (raw >= 'A' && raw <= 'Z')
                        || (raw >= '0' && raw <= '9') || raw == ' ' || raw == '_') {
                    ch = String.valueOf(raw);
                }
                branches.add(ch + e.getValue().toRegex());
            }
            String inner = branches.size() == 1 ? branches.get(0) : "(?:" + String.join("|", branches) + ")";
            return terminal ? "(?:" + inner + ")?" : inner;
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
