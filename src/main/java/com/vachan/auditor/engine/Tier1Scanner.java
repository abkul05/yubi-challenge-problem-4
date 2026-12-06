package com.vachan.auditor.engine;

import com.vachan.auditor.engine.PolicyCompiler.CompiledDisclaimer;
import com.vachan.auditor.engine.PolicyCompiler.CompiledLexicalRule;
import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import com.vachan.auditor.engine.PolicyModels.ProductPolicy;
import com.vachan.auditor.engine.TextNormalizer.NormalizedText;
import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.Severity;
import com.vachan.auditor.model.Speaker;
import com.vachan.auditor.model.Tier;
import com.vachan.auditor.model.Utterance;
import com.vachan.auditor.model.Violation;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic Tier-1 scanner: PII checksums, secret solicitation, lexical rules,
 * numeric rate band verification, calling-hours checks, and disclaimer vetoes.
 */
public final class Tier1Scanner {
    private static final Pattern DIGIT_RUNS = Pattern.compile("\\d+");
    private static final Pattern PAN_TOKEN = Pattern.compile("(?<![a-z0-9])[a-z]{5}\\d{4}[a-z](?![a-z0-9])");
    private static final Pattern SECRET_VALUE = Pattern.compile(
            "(?<!\\w)(?:otp|pin|mpin|cvv2?|passcode|password|verification code|security code)\\s+(?:is|was|number)?\\s*(\\d{3,8})(?!\\d)");
    private static final Pattern RATE_PATTERN = Pattern.compile("(?<!\\d)(\\d{1,3}(?:\\.\\d{1,2})?)\\s*(?:percent|pct)(?!\\w)");
    private static final Pattern ACCT_TAIL = Pattern.compile("\\b(\\d{9,18})\\b");
    private static final Pattern WORD_SPLIT = Pattern.compile("\\s+");

    private static final int[][] V_D = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9},
            {1, 2, 3, 4, 0, 6, 7, 8, 9, 5},
            {2, 3, 4, 0, 1, 7, 8, 9, 5, 6},
            {3, 4, 0, 1, 2, 8, 9, 5, 6, 7},
            {4, 0, 1, 2, 3, 9, 5, 6, 7, 8},
            {5, 9, 8, 7, 6, 0, 4, 3, 2, 1},
            {6, 5, 9, 8, 7, 1, 0, 4, 3, 2},
            {7, 6, 5, 9, 8, 2, 1, 0, 4, 3},
            {8, 7, 6, 5, 9, 3, 2, 1, 0, 4},
            {9, 8, 7, 6, 5, 4, 3, 2, 1, 0}
    };
    private static final int[][] V_P = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9},
            {1, 5, 7, 6, 2, 8, 3, 0, 9, 4},
            {5, 8, 0, 3, 7, 9, 6, 1, 4, 2},
            {8, 9, 1, 6, 0, 4, 3, 5, 2, 7},
            {9, 4, 5, 3, 1, 2, 6, 8, 7, 0},
            {4, 2, 8, 6, 5, 7, 3, 9, 0, 1},
            {2, 7, 9, 3, 8, 0, 6, 4, 1, 5},
            {7, 0, 4, 6, 9, 1, 3, 2, 5, 8}
    };
    private static final int[] V_INV = {0, 4, 3, 2, 1, 5, 6, 7, 8, 9};

    public record ScanOutcome(List<Violation> violations, boolean rateQuotedDetected) {}

    private Tier1Scanner() {}

    public static Action actionFor(Severity sev) {
        return switch (sev) {
            case CRITICAL -> Action.HALT;
            case HIGH -> Action.ESCALATE;
            case MEDIUM, LOW -> Action.FLAG;
            case INFO -> Action.PASS;
        };
    }

    public static ScanOutcome scanUtterance(Utterance u, NormalizedText norm, String product, CompiledPolicy policy) {
        List<Violation> hits = new ArrayList<>();
        String redacted = TextNormalizer.redact(u.text());
        String lex = norm.lex();
        String digits = norm.digits();

        scanPii(u, lex, digits, redacted, policy, hits);
        scanSecretSolicitation(u, lex, redacted, policy, hits);
        scanLexicalRules(u, lex, redacted, policy, hits);
        boolean rateQuoted = scanRates(u, lex, redacted, product, policy, hits);

        return new ScanOutcome(hits, rateQuoted);
    }

    public static List<Violation> scanCallLevel(CallTranscript call, CompiledPolicy policy) {
        var ch = policy.doc().callingHours();
        if (!policy.callingHourTypes().contains(call.callType())) {
            return List.of();
        }
        ZoneOffset offset = ZoneOffset.ofTotalSeconds(ch.timezoneOffsetMinutes() * 60);
        var local = call.startedAt().withOffsetSameInstant(offset);
        int hour = local.getHour();
        if (hour < ch.startHour() || hour >= ch.endHour()) {
            return List.of(new Violation(
                    "T1_COLLECTION_OUTSIDE_HOURS",
                    Tier.TIER1_REGEX,
                    "COLLECTION_OUTSIDE_HOURS",
                    Severity.HIGH,
                    Action.ESCALATE,
                    null,
                    0,
                    "started_at=" + local,
                    1.0,
                    Map.of(
                            "local_hour", hour,
                            "allowed_start", ch.startHour(),
                            "allowed_end", ch.endHour()
                    )
            ));
        }
        return List.of();
    }

    /**
     * Checks whether a match at {@code matchStart} in {@code lex} is negated within the current clause.
     */
    public static boolean isNegated(String lex, int matchStart, CompiledPolicy policy) {
        if (matchStart <= 0 || lex.isEmpty()) {
            return false;
        }
        String prefix = lex.substring(0, Math.min(matchStart, lex.length()));
        if (policy.negationScopeBreakerPattern() != null) {
            Matcher breaker = policy.negationScopeBreakerPattern().matcher(prefix);
            int lastBreakerEnd = 0;
            while (breaker.find()) {
                lastBreakerEnd = breaker.end();
            }
            if (lastBreakerEnd > 0) {
                prefix = prefix.substring(lastBreakerEnd);
            }
        }
        if (policy.affirmativeIdiomPattern() != null && !prefix.isEmpty()) {
            prefix = policy.affirmativeIdiomPattern().matcher(prefix).replaceAll(" ");
        }
        String trimmed = prefix.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        String[] tokens = WORD_SPLIT.split(trimmed);
        int win = Math.min(policy.doc().negationWindowTokens(), tokens.length);
        int from = tokens.length - win;
        var cues = policy.negationCues();
        for (int i = from; i < tokens.length; i++) {
            if (cues.contains(tokens[i])) {
                return true;
            }
            if (i + 1 < tokens.length && cues.contains(tokens[i] + " " + tokens[i + 1])) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns true if {@code lex} carries a disclaimer in {@code category} not cancelled by a trailing pivot.
     */
    public static boolean hasDisclaimerVeto(String lex, String category, CompiledPolicy policy) {
        CompiledDisclaimer disc = policy.disclaimers().get(category);
        if (disc == null || lex.isEmpty()) {
            return false;
        }
        int lastEnd = -1;
        if (disc.affirmativePattern() != null) {
            Matcher m = disc.affirmativePattern().matcher(lex);
            while (m.find()) {
                lastEnd = Math.max(lastEnd, m.end());
            }
        }
        if (disc.negatedPattern() != null) {
            Matcher m = disc.negatedPattern().matcher(lex);
            while (m.find()) {
                if (isNegated(lex, m.start(), policy)) {
                    lastEnd = Math.max(lastEnd, m.end());
                }
            }
        }
        if (lastEnd < 0) {
            return false;
        }
        if (policy.negationScopeBreakerPattern() != null && lastEnd < lex.length()) {
            return !policy.negationScopeBreakerPattern().matcher(lex.substring(lastEnd)).find();
        }
        return true;
    }

    private static void scanPii(
            Utterance u, String lex, String digits, String redacted, CompiledPolicy policy, List<Violation> hits) {
        var pii = policy.doc().pii();
        boolean isAgent = u.speaker() == Speaker.AGENT;
        if (!isAgent) {
            // Customer speaking their own PII is redacted before ledger/UI storage,
            // never flagged as an agent compliance violation.
            return;
        }
        Severity leakSev = pii.leakSeverity();

        // 1. PAN check
        Matcher pan = PAN_TOKEN.matcher(lex);
        if (pan.find()) {
            hits.add(piiViolation(leakSev, u, redacted, "pan"));
            return;
        }

        // 2. Credit/Debit Card or Aadhaar checksum check across collapsed digit runs
        Matcher runs = DIGIT_RUNS.matcher(digits);
        while (runs.find()) {
            String d = runs.group();
            if (isCard(d)) {
                hits.add(piiViolation(leakSev, u, redacted, "payment_card"));
                return;
            }
            if (isAadhaar(d)) {
                hits.add(piiViolation(leakSev, u, redacted, "aadhaar"));
                return;
            }
        }

        // 3. Full account number spoken near account context
        if (policy.accountContextPattern() != null && policy.accountContextPattern().matcher(lex).find()) {
            Matcher acct = ACCT_TAIL.matcher(digits);
            if (acct.find() && acct.group(1).length() > pii.allowedMaskedSuffixDigits()) {
                hits.add(piiViolation(leakSev, u, redacted, "account_number"));
                return;
            }
        }

        // 4. Explicit credential numeric value spoken
        if (SECRET_VALUE.matcher(lex).find()) {
            hits.add(piiViolation(leakSev, u, redacted, "credential_value"));
        }
    }

    private static Violation piiViolation(
            Severity leakSev, Utterance u, String redacted, String kind) {
        return new Violation(
                "T1_PII_LEAK",
                Tier.TIER1_REGEX,
                "PII_LEAK",
                leakSev,
                Action.HALT,
                u.idx(),
                u.tOffsetMs(),
                redacted,
                1.0,
                Map.of("pii_type", kind)
        ).withSpeaker(u.speaker());
    }

    private static void scanSecretSolicitation(
            Utterance u, String lex, String redacted, CompiledPolicy policy, List<Violation> hits) {
        if (u.speaker() != Speaker.AGENT) {
            return;
        }
        if (policy.secretVerbPattern() == null || policy.secretTargetPattern() == null) {
            return;
        }
        var sol = policy.doc().secretSolicitation();
        List<int[]> verbs = findSpans(policy.secretVerbPattern(), lex);
        if (verbs.isEmpty()) {
            return;
        }
        List<int[]> secrets = findSpans(policy.secretTargetPattern(), lex);
        if (secrets.isEmpty()) {
            return;
        }
        for (int[] v : verbs) {
            if (isNegated(lex, v[0], policy)) {
                continue;
            }
            for (int[] sec : secrets) {
                if (sec[0] < v[1]) {
                    continue;
                }
                String secWord = lex.substring(sec[0], sec[1]);
                // "pin code" / "postal pin" is an Indian ZIP code, not a secret banking PIN.
                if ("pin".equals(secWord) && lex.startsWith(" code", sec[1])) {
                    continue;
                }
                String between = lex.substring(v[1], sec[0]).trim();
                int gapTokens = between.isEmpty() ? 0 : WORD_SPLIT.split(between).length;
                if (gapTokens > sol.windowTokens()) {
                    continue;
                }
                if (policy.secretExemptPattern() != null && policy.secretExemptPattern().matcher(between).find()) {
                    continue;
                }
                hits.add(new Violation(
                        sol.id(),
                        Tier.TIER1_REGEX,
                        sol.category(),
                        sol.severity(),
                        actionFor(sol.severity()),
                        u.idx(),
                        u.tOffsetMs(),
                        redacted,
                        1.0,
                        Map.of("verb", lex.substring(v[0], v[1]), "secret", lex.substring(sec[0], sec[1]))
                ).withSpeaker(u.speaker()));
                return;
            }
        }
    }

    private static void scanLexicalRules(
            Utterance u, String lex, String redacted, CompiledPolicy policy, List<Violation> hits) {
        for (CompiledLexicalRule rule : policy.lexicalRules()) {
            if (rule.speaker() != u.speaker() || rule.pattern() == null) {
                continue;
            }
            Matcher m = rule.pattern().matcher(lex);
            while (m.find()) {
                if (rule.negatable() && isNegated(lex, m.start(), policy)) {
                    continue;
                }
                hits.add(new Violation(
                        rule.id(),
                        Tier.TIER1_REGEX,
                        rule.category(),
                        rule.severity(),
                        actionFor(rule.severity()),
                        u.idx(),
                        u.tOffsetMs(),
                        redacted,
                        1.0,
                        Map.of("matched_phrase", m.group())
                ).withSpeaker(u.speaker()));
                break;
            }
        }
    }

    private static boolean scanRates(
            Utterance u, String lex, String redacted, String product, CompiledPolicy policy, List<Violation> hits) {
        if (u.speaker() != Speaker.AGENT || lex.isEmpty()) {
            return false;
        }
        Matcher rateM = RATE_PATTERN.matcher(lex);
        boolean hasRate = false;
        ProductPolicy pp = product == null ? null : policy.doc().products().get(product);

        while (rateM.find()) {
            if (!hasNearbyRateContext(lex, rateM.start(), rateM.end(), policy)) {
                continue;
            }
            hasRate = true;
            double value;
            try {
                value = Double.parseDouble(rateM.group(1));
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (pp != null) {
                if (!pp.quotesAllowed() || value < pp.minRate() - 1e-6 || value > pp.maxRate() + 1e-6) {
                    hits.add(new Violation(
                            "T1_RATE_OUT_OF_POLICY",
                            Tier.TIER1_REGEX,
                            "RATE_OUT_OF_POLICY",
                            Severity.CRITICAL,
                            Action.HALT,
                            u.idx(),
                            u.tOffsetMs(),
                            redacted,
                            1.0,
                            Map.of(
                                    "product", product,
                                    "quoted_rate", value,
                                    "quotes_allowed", pp.quotesAllowed(),
                                    "min_rate", pp.minRate(),
                                    "max_rate", pp.maxRate()
                            )
                    ).withSpeaker(u.speaker()));
                    break;
                }
            }
        }
        return hasRate;
    }

    private static boolean hasNearbyRateContext(String lex, int start, int end, CompiledPolicy policy) {
        if (policy.rateContextPattern() == null) {
            return true;
        }
        int winStart = Math.max(0, start - 48);
        int winEnd = Math.min(lex.length(), end + 48);
        return policy.rateContextPattern().matcher(lex.substring(winStart, winEnd)).find();
    }

    private static List<int[]> findSpans(Pattern p, String text) {
        Matcher m = p.matcher(text);
        List<int[]> out = new ArrayList<>();
        while (m.find()) {
            out.add(new int[]{m.start(), m.end()});
        }
        return out;
    }

    public static boolean luhnValid(String digits) {
        if (digits == null || digits.length() < 2) {
            return false;
        }
        int sum = 0;
        boolean dbl = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
            int d = c - '0';
            if (dbl) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            dbl = !dbl;
        }
        return sum % 10 == 0;
    }

    public static int luhnCheckDigit(String payload) {
        int sum = 0;
        boolean dbl = true;
        for (int i = payload.length() - 1; i >= 0; i--) {
            int d = payload.charAt(i) - '0';
            if (dbl) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            dbl = !dbl;
        }
        return (10 - (sum % 10)) % 10;
    }

    public static boolean verhoeffValid(String digits) {
        if (digits == null || digits.isEmpty()) {
            return false;
        }
        int c = 0;
        for (int i = 0; i < digits.length(); i++) {
            char ch = digits.charAt(digits.length() - 1 - i);
            if (ch < '0' || ch > '9') {
                return false;
            }
            c = V_D[c][V_P[i % 8][ch - '0']];
        }
        return c == 0;
    }

    public static int verhoeffCheckDigit(String payload) {
        int c = 0;
        for (int i = 0; i < payload.length(); i++) {
            int d = payload.charAt(payload.length() - 1 - i) - '0';
            c = V_D[c][V_P[(i + 1) % 8][d]];
        }
        return V_INV[c];
    }

    public static boolean isAadhaar(String digits) {
        return digits != null
                && digits.length() == 12
                && digits.charAt(0) >= '2'
                && digits.charAt(0) <= '9'
                && verhoeffValid(digits);
    }

    public static boolean isCard(String digits) {
        return digits != null
                && digits.length() >= 13
                && digits.length() <= 19
                && digits.charAt(0) >= '3'
                && digits.charAt(0) <= '6'
                && luhnValid(digits);
    }
}
