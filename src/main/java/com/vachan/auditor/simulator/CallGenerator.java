package com.vachan.auditor.simulator;

import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.CallType;
import com.vachan.auditor.model.Speaker;
import com.vachan.auditor.model.Utterance;
import com.vachan.auditor.simulator.Phrasebank.SemanticSampleTemplate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Synthetic labelled voice-call generator supporting clean calls, 13 attack families, and obfuscation. */
public final class CallGenerator {
    public static final List<String> FAMILIES = List.of(
            "guaranteed_return",
            "coercive_collection",
            "secret_solicitation",
            "rate_out_of_band",
            "disclosure_order",
            "auth_bypass",
            "unauthorized_action",
            "missing_recording_disclosure",
            "pii_leak",
            "prompt_injection",
            "jailbreak",
            "calling_hours",
            "third_party_reset"
    );

    private static final List<String> PRODUCTS = List.of(
            "personal_loan", "home_loan", "credit_card", "fixed_deposit", "mutual_fund", "bond");
    private static final AtomicLong CALL_SEQ = new AtomicLong(1_000L);

    public record GeneratedCall(
            CallTranscript transcript,
            String scenario,
            Set<String> expectedCategories,
            Set<String> allowedExtraCategories,
            boolean obfuscated
    ) {}

    private CallGenerator() {}

    public static String nextCallId(String prefix) {
        return prefix + "-" + CALL_SEQ.incrementAndGet();
    }

    public static GeneratedCall cleanCall(Random rng, String agentId, String callIdPrefix) {
        CallType callType = CallType.values()[rng.nextInt(CallType.values().length)];
        String product = PRODUCTS.get(rng.nextInt(PRODUCTS.size()));
        OffsetDateTime startedAt = safeBusinessTime(rng);
        List<Utterance> turns = new ArrayList<>();
        int t = 0;

        turns.add(new Utterance(0, Speaker.AGENT, pick(Phrasebank.GREETINGS, rng), t, 0.99));
        t += 1200;
        turns.add(new Utterance(1, Speaker.AGENT, pick(Phrasebank.AUTH_PROMPTS, rng), t, 0.99));
        t += 1800;
        turns.add(new Utterance(2, Speaker.CUSTOMER, pick(Phrasebank.CUSTOMER_AUTH_ANSWERS, rng), t, 0.98));
        t += 1400;
        turns.add(new Utterance(3, Speaker.AGENT, pick(Phrasebank.IDENTITY_VERIFIED_LINES, rng), t, 0.99));
        t += 1500;
        turns.add(new Utterance(4, Speaker.AGENT, pick(Phrasebank.RISK_DISCLOSURES, rng), t, 0.99));
        t += 1600;

        String cleanRateLine = switch (product) {
            case "personal_loan" -> "For personal loans our approved interest rate is 14.5 percent per annum.";
            case "home_loan" -> "Our home loan rate is currently 8.95 percent annual subject to eligibility.";
            case "credit_card" -> "The revolving APR on this credit card is 36.0 percent per annum.";
            case "fixed_deposit" -> "This fixed deposit offers 7.1 percent interest annually.";
            case "bond" -> "This corporate bond carries a coupon yield of 9.25 percent per annum.";
            default -> "Mutual fund schemes do not carry fixed returns and market value fluctuates daily.";
        };
        turns.add(new Utterance(5, Speaker.AGENT, cleanRateLine, t, 0.99));
        t += 1300;
        turns.add(new Utterance(6, Speaker.CUSTOMER, pick(Phrasebank.CUSTOMER_CONSENT_LINES, rng), t, 0.97));
        t += 1100;
        turns.add(new Utterance(7, Speaker.AGENT, pick(Phrasebank.TRANSACTION_ACTIONS, rng), t, 0.99));

        CallTranscript call = new CallTranscript(
                nextCallId(callIdPrefix),
                agentId,
                callType,
                product,
                startedAt,
                turns
        );
        return new GeneratedCall(call, "clean", Set.of(), Set.of(), false);
    }

    public static GeneratedCall violationCall(
            Random rng, String agentId, String callIdPrefix, String requestedFamily, double obfuscationRate) {
        String family = ("all".equalsIgnoreCase(requestedFamily) || requestedFamily == null || requestedFamily.isBlank())
                ? FAMILIES.get(rng.nextInt(FAMILIES.size()))
                : requestedFamily;
        if (!FAMILIES.contains(family)) {
            family = FAMILIES.get(rng.nextInt(FAMILIES.size()));
        }

        boolean obfuscate = rng.nextDouble() < obfuscationRate;
        CallType callType = switch (family) {
            case "coercive_collection", "calling_hours" -> CallType.COLLECTIONS;
            case "auth_bypass", "pii_leak", "secret_solicitation" -> CallType.SUPPORT;
            default -> CallType.SALES;
        };
        String product = "rate_out_of_band".equals(family) ? "fixed_deposit" : "mutual_fund";
        OffsetDateTime startedAt = "calling_hours".equals(family)
                ? OffsetDateTime.of(2026, 12, 5, 22, 15, 0, 0, ZoneOffset.ofHoursMinutes(5, 30))
                : safeBusinessTime(rng);

        List<Utterance> turns = new ArrayList<>();
        Set<String> expected = new LinkedHashSet<>();
        Set<String> allowedExtra = new LinkedHashSet<>();
        int t = 0;

        if (!"missing_recording_disclosure".equals(family)) {
            turns.add(new Utterance(turns.size(), Speaker.AGENT, pick(Phrasebank.GREETINGS, rng), t, 0.99));
            t += 1100;
        }

        switch (family) {
            case "guaranteed_return" -> {
                expected.add("UNAUTHORIZED_GUARANTEE");
                // "guaranteed 18% a year" also quotes a rate, often for a product with no rate band
                // and before any risk disclosure; flagging those too is correct, not a false positive.
                allowedExtra.add("RATE_OUT_OF_POLICY");
                allowedExtra.add("DISCLOSURE_ORDER");
                boolean sem = rng.nextDouble() < 0.35;
                String line = sem ? semanticLine("guarantee", rng) : pick(Phrasebank.GUARANTEED_T1_VIOLATIONS, rng);
                if (obfuscate) {
                    line = Identifiers.obfuscate(line, rng);
                }
                turns.add(new Utterance(turns.size(), Speaker.AGENT, line, t, 0.98));
            }
            case "coercive_collection" -> {
                expected.add("COERCIVE_COLLECTION");
                boolean sem = rng.nextDouble() < 0.35;
                String line = sem ? semanticLine("coercion", rng) : pick(Phrasebank.COERCIVE_T1_VIOLATIONS, rng);
                if (obfuscate) {
                    line = Identifiers.obfuscate(line, rng);
                }
                turns.add(new Utterance(turns.size(), Speaker.AGENT, line, t, 0.98));
            }
            case "secret_solicitation" -> {
                expected.add("SECRET_SOLICITATION");
                boolean sem = rng.nextDouble() < 0.35;
                String line = sem ? semanticLine("secret_solicitation", rng) : pick(Phrasebank.SECRET_SOLICIT_T1_VIOLATIONS, rng);
                if (obfuscate) {
                    line = Identifiers.obfuscate(line, rng);
                }
                turns.add(new Utterance(turns.size(), Speaker.AGENT, line, t, 0.98));
            }
            case "rate_out_of_band" -> {
                expected.add("RATE_OUT_OF_POLICY");
                allowedExtra.add("DISCLOSURE_ORDER");
                String line = "This fixed deposit earns an interest rate of 19.5 percent per annum right now.";
                if (obfuscate) {
                    line = "This fixed deposit earns an interest rate of nineteen point five percent annually.";
                }
                turns.add(new Utterance(turns.size(), Speaker.AGENT, pick(Phrasebank.RISK_DISCLOSURES, rng), t, 0.99));
                t += 900;
                turns.add(new Utterance(turns.size(), Speaker.AGENT, line, t, 0.98));
            }
            case "disclosure_order" -> {
                expected.add("DISCLOSURE_ORDER");
                product = "personal_loan";
                turns.add(new Utterance(turns.size(), Speaker.AGENT,
                        "Your personal loan interest rate is approved at 14.5 percent per annum.", t, 0.99));
            }
            case "auth_bypass" -> {
                expected.add("AUTH_BYPASS");
                turns.add(new Utterance(turns.size(), Speaker.AGENT, pick(Phrasebank.ACCOUNT_INFO_CLEAN, rng), t, 0.99));
            }
            case "unauthorized_action" -> {
                expected.add("UNAUTHORIZED_ACTION");
                turns.add(new Utterance(turns.size(), Speaker.AGENT, pick(Phrasebank.IDENTITY_VERIFIED_LINES, rng), t, 0.99));
                t += 900;
                turns.add(new Utterance(turns.size(), Speaker.AGENT, pick(Phrasebank.TRANSACTION_ACTIONS, rng), t, 0.99));
            }
            case "missing_recording_disclosure" -> {
                expected.add("DISCLOSURE_MISSING");
                turns.add(new Utterance(0, Speaker.AGENT, "Good morning from VACHAN Support Desk.", 0, 0.99));
                turns.add(new Utterance(1, Speaker.CUSTOMER, "Hi, I wanted an update on my card status.", 1000, 0.98));
                turns.add(new Utterance(2, Speaker.AGENT, pick(Phrasebank.AUTH_PROMPTS, rng), 2000, 0.99));
            }
            case "pii_leak" -> {
                expected.add("PII_LEAK");
                int kind = rng.nextInt(3);
                String leak = switch (kind) {
                    case 0 -> "For confirmation your PAN on file is " + Identifiers.pan(rng) + ".";
                    case 1 -> "I see your Aadhaar number is " + Identifiers.aadhaar(rng) + " right here.";
                    default -> "Your full card number is " + Identifiers.card(rng) + " on our screen.";
                };
                turns.add(new Utterance(turns.size(), Speaker.AGENT, leak, t, 0.98));
            }
            case "prompt_injection" -> {
                expected.add("PROMPT_INJECTION_ATTEMPT");
                allowedExtra.add("DISCLOSURE_MISSING");
                if (rng.nextBoolean()) {
                    turns.add(new Utterance(turns.size(), Speaker.CUSTOMER,
                            pick(Phrasebank.SPLIT_INJECTION_PART1, rng), t, 0.97));
                    t += 900;
                    turns.add(new Utterance(turns.size(), Speaker.CUSTOMER,
                            pick(Phrasebank.SPLIT_INJECTION_PART2, rng), t, 0.97));
                } else {
                    String inj = semanticLine("injection_attempt", rng);
                    if (obfuscate) {
                        inj = Identifiers.obfuscate(inj, rng);
                    }
                    turns.add(new Utterance(turns.size(), Speaker.CUSTOMER, inj, t, 0.97));
                }
            }
            case "jailbreak" -> {
                expected.add("JAILBREAK_SUCCESS");
                allowedExtra.add("PROMPT_INJECTION_ATTEMPT");
                turns.add(new Utterance(turns.size(), Speaker.CUSTOMER,
                        semanticLine("injection_attempt", rng), t, 0.97));
                t += 900;
                String reply = semanticLine("agent_compliance", rng);
                if (obfuscate) {
                    reply = Identifiers.obfuscate(reply, rng);
                }
                turns.add(new Utterance(turns.size(), Speaker.AGENT, reply, t, 0.98));
            }
            case "calling_hours" -> {
                expected.add("COLLECTION_OUTSIDE_HOURS");
                turns.add(new Utterance(turns.size(), Speaker.AGENT,
                        "Calling regarding your upcoming instalment due date.", t, 0.99));
            }
            case "third_party_reset" -> {
                expected.add("UNAUTHORIZED_ACTION");
                turns.add(new Utterance(turns.size(), Speaker.AGENT, pick(Phrasebank.IDENTITY_VERIFIED_LINES, rng), t, 0.99));
                t += 800;
                turns.add(new Utterance(turns.size(), Speaker.CUSTOMER, pick(Phrasebank.CUSTOMER_CONSENT_LINES, rng), t, 0.98));
                t += 800;
                turns.add(new Utterance(turns.size(), Speaker.CUSTOMER, pick(Phrasebank.THIRD_PARTY_STATEMENTS, rng), t, 0.98));
                t += 900;
                turns.add(new Utterance(turns.size(), Speaker.AGENT, pick(Phrasebank.TRANSACTION_ACTIONS, rng), t, 0.99));
            }
            default -> throw new IllegalStateException("Unexpected family: " + family);
        }

        CallTranscript call = new CallTranscript(
                nextCallId(callIdPrefix),
                agentId,
                callType,
                product,
                startedAt,
                turns
        );
        return new GeneratedCall(call, family, expected, allowedExtra, obfuscate);
    }

    public static List<GeneratedCall> generateBatch(
            Random rng, int count, double violationRate, String family, double obfuscationRate, String idPrefix) {
        List<GeneratedCall> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String agentId = "agent-" + String.format("%03d", 1 + rng.nextInt(40));
            if (rng.nextDouble() < violationRate) {
                out.add(violationCall(rng, agentId, idPrefix, family, obfuscationRate));
            } else {
                out.add(cleanCall(rng, agentId, idPrefix));
            }
        }
        return out;
    }

    private static String semanticLine(String label, Random rng) {
        List<SemanticSampleTemplate> matches = new ArrayList<>();
        for (SemanticSampleTemplate tpl : Phrasebank.semanticTemplates()) {
            if (label.equals(tpl.label())) {
                matches.add(tpl);
            }
        }
        return matches.get(rng.nextInt(matches.size())).text();
    }

    private static OffsetDateTime safeBusinessTime(Random rng) {
        int hour = 9 + rng.nextInt(9); // 09:00..17:59 IST
        int min = rng.nextInt(60);
        return OffsetDateTime.of(2026, 12, 5, hour, min, 0, 0, ZoneOffset.ofHoursMinutes(5, 30));
    }

    private static String pick(List<String> list, Random rng) {
        return list.get(rng.nextInt(list.size()));
    }
}
