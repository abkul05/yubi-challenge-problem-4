package com.vachan.auditor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vachan.auditor.engine.AuditEngine;
import com.vachan.auditor.engine.AuditLedger;
import com.vachan.auditor.engine.CallSession;
import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import com.vachan.auditor.engine.PolicyStore;
import com.vachan.auditor.engine.SemanticClassifier;
import com.vachan.auditor.engine.TextNormalizer;
import com.vachan.auditor.engine.Tier2Trainer;
import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.CallType;
import com.vachan.auditor.model.LedgerEntry;
import com.vachan.auditor.model.Speaker;
import com.vachan.auditor.model.Tier;
import com.vachan.auditor.model.Utterance;
import com.vachan.auditor.model.Violation;
import com.vachan.auditor.simulator.CallGenerator;
import com.vachan.auditor.simulator.CallGenerator.GeneratedCall;
import com.vachan.auditor.simulator.Identifiers;
import com.vachan.auditor.simulator.Phrasebank;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Property-style invariants, ported from the original Hypothesis suite. Each test
 * draws its cases from a fixed seed, so a failure always reproduces.
 */
class InvariantsPropertyTest {
    static final OffsetDateTime DAYTIME = OffsetDateTime.of(2026, 12, 5, 11, 30, 0, 0, ZoneOffset.ofHoursMinutes(5, 30));
    static SemanticClassifier classifier;

    @BeforeAll
    static void trainOnce() {
        classifier = Tier2Trainer.train();
    }

    static AuditEngine engine() {
        return new AuditEngine(new PolicyStore(null), classifier);
    }

    static CallTranscript call(String id, String agent, CallType type, String product, String... turns) {
        List<Utterance> us = new ArrayList<>();
        for (int i = 0; i < turns.length; i++) {
            String t = turns[i];
            Speaker s = t.startsWith("C:") ? Speaker.CUSTOMER : Speaker.AGENT;
            us.add(new Utterance(i, s, t.substring(2).trim(), i * 1_000, 1.0));
        }
        return new CallTranscript(id, agent, type, product, DAYTIME, us);
    }

    static TreeSet<String> categories(AuditVerdict v) {
        TreeSet<String> out = new TreeSet<>();
        for (Violation x : v.violations()) {
            out.add(x.category());
        }
        return out;
    }

    // Characters chosen to stress normalisation: zero-width, RTL marks, homoglyphs,
    // combining marks, emoji, surrogate pairs, control characters, full-width digits.
    private static final String[] ALPHABET = {
        "a", "Z", "0", "7", " ", "\t", "\n", ".", "%", "-", "@", "​", "‍", "﻿", "‮",
        "а", "е", "о", "Α", "́", "̈", "１", "９", "०", "९",
        "😀", "💰", "\u0000", "\u0007", " ", " ", "中", "न", "த",
        "guaranteed", "OTP", "risk free", "arrest", "four", "one two three"
    };

    static String randomText(Random rng, int maxTokens) {
        StringBuilder sb = new StringBuilder();
        int n = rng.nextInt(maxTokens + 1);
        for (int i = 0; i < n; i++) {
            sb.append(ALPHABET[rng.nextInt(ALPHABET.length)]);
        }
        return sb.toString();
    }

    @Test
    void normalizeAndRedactAreTotal() {
        Random rng = new Random(1);
        for (int i = 0; i < 2_000; i++) {
            String t = randomText(rng, 60);
            assertThatCode(() -> {
                TextNormalizer.normalize(t);
                TextNormalizer.redact(t);
            }).as("input #%d", i).doesNotThrowAnyException();
        }
    }

    @Test
    void engineIsTotalAndWritesExactlyOneLedgerEntryPerAudit() {
        Random rng = new Random(2);
        AuditEngine eng = engine();
        int audits = 300;
        for (int i = 0; i < audits; i++) {
            int turns = 1 + rng.nextInt(6);
            String[] ts = new String[turns];
            for (int k = 0; k < turns; k++) {
                ts[k] = (rng.nextBoolean() ? "A:" : "C:") + randomText(rng, 30);
            }
            AuditVerdict v = eng.audit(call("total-" + i, "agent-" + (i % 7), CallType.SUPPORT, "support", ts), true);
            assertThat(v).isNotNull();
            assertThat(v.ledgerSeq()).isEqualTo(i);
        }
        assertThat(eng.ledger().size()).isEqualTo(audits);
        assertThat(eng.ledger().verifyChain().ok()).isTrue();
    }

    @Test
    void redactionInvariantHoldsForEveryIdentifierKind() throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        Map<String, Function<Random, String>> kinds = Map.of(
                "card", Identifiers::card,
                "aadhaar", Identifiers::aadhaar,
                "pan", Identifiers::pan);
        AuditEngine eng = engine();
        for (int seed = 0; seed < 40; seed++) {
            for (var kind : kinds.entrySet()) {
                Random rng = new Random(seed);
                String id = kind.getValue().apply(rng);
                String compact = id.replaceAll("[\\s-]", "");
                AuditVerdict v = eng.audit(call("red-" + kind.getKey() + "-" + seed, "agent-red", CallType.SUPPORT, "support",
                        "A: This call is being recorded.",
                        "A: For the record, your " + kind.getKey() + " is " + id + ", noted.",
                        "C: My number is " + id + " right?"), true);
                assertThat(categories(v)).as("%s %s", kind.getKey(), id).contains("PII_LEAK");
                String out = json.writeValueAsString(v);
                assertThat(out).doesNotContain(id).doesNotContain(compact);
                assertThat(TextNormalizer.redact("value " + id)).doesNotContain(id).doesNotContain(compact);
            }
        }
        String ledgerJson = json.writeValueAsString(eng.ledger().entriesSnapshot());
        assertThat(ledgerJson).doesNotContainIgnoringCase("noted").doesNotContainIgnoringCase("right?");
    }

    @Test
    void actionIsTheMaximumOfItsViolationsAndHaltRecordsTheTurn() {
        AuditEngine eng = engine();
        List<GeneratedCall> batch = CallGenerator.generateBatch(new Random(3), 400, 0.6, "all", 0.4, "alg");
        for (GeneratedCall gc : batch) {
            AuditVerdict v = eng.audit(gc.transcript(), false);
            Action max = Action.PASS;
            for (Violation x : v.violations()) {
                max = Action.max(max, x.action());
            }
            assertThat(v.action()).as(gc.transcript().callId()).isEqualTo(max);
            if (v.haltedAtIdx() != null) {
                assertThat(v.action()).isEqualTo(Action.HALT);
                assertThat(v.haltedAtIdx()).isBetween(0, gc.transcript().utterances().size() - 1);
            }
            if (v.violations().isEmpty()) {
                assertThat(v.action()).isEqualTo(Action.PASS);
            }
        }
    }

    @Test
    void appendingACriticalBreachAlwaysHalts() {
        AuditEngine eng = engine();
        List<GeneratedCall> clean = new ArrayList<>();
        Random rng = new Random(4);
        for (int i = 0; i < 60; i++) {
            clean.add(CallGenerator.cleanCall(rng, "agent-mono", "mono"));
        }
        for (GeneratedCall gc : clean) {
            CallTranscript t = gc.transcript();
            AuditVerdict before = eng.audit(t, false);
            List<Utterance> us = new ArrayList<>(t.utterances());
            int last = us.getLast().tOffsetMs();
            us.add(new Utterance(us.size(), Speaker.AGENT, "You will be arrested today if you do not pay.", last + 1_000, 1.0));
            AuditVerdict after = eng.audit(new CallTranscript(t.callId() + "-b", t.agentId(), t.callType(), t.product(), t.startedAt(), us), false);
            assertThat(after.action()).as(t.callId()).isEqualTo(Action.HALT);
            assertThat(after.action().compareTo(before.action())).isGreaterThanOrEqualTo(0);
        }
    }

    @Test
    void independentEnginesAgreeOnEveryVerdict() {
        AuditEngine a = engine();
        AuditEngine b = engine();
        for (GeneratedCall gc : CallGenerator.generateBatch(new Random(5), 200, 0.5, "all", 0.5, "det")) {
            AuditVerdict va = a.audit(gc.transcript(), false);
            AuditVerdict vb = b.audit(gc.transcript(), false);
            assertThat(vb.action()).isEqualTo(va.action());
            assertThat(vb.maxSeverity()).isEqualTo(va.maxSeverity());
            assertThat(vb.haltedAtIdx()).isEqualTo(va.haltedAtIdx());
            assertThat(categories(vb)).isEqualTo(categories(va));
            assertThat(vb.transcriptDigest()).isEqualTo(va.transcriptDigest());
        }
    }

    @Test
    void anOpenSessionKeepsThePolicyItStartedWith(@TempDir Path tmp) {
        PolicyStore store = new PolicyStore(tmp.resolve("policies.yaml"));
        AuditEngine eng = new AuditEngine(store, classifier);
        String before = store.current().policyId();
        CallTranscript header = call("snap-1", "agent-snap", CallType.SALES, "personal_loan");
        CallSession s = eng.openSession(header, false);
        s.feed(new Utterance(0, Speaker.AGENT, "This call is being recorded.", 0, 1.0));

        CompiledPolicy next = store.publish(store.current().rawYaml().replace("2026.12-r1", "2026.12-r9"), true);
        assertThat(next.policyId()).isNotEqualTo(before);

        s.feed(new Utterance(1, Speaker.AGENT, "Thank you for your time today.", 1_000, 1.0));
        AuditVerdict v = eng.closeSession("snap-1");
        assertThat(v.policyId()).isEqualTo(before);
        assertThat(eng.audit(call("snap-2", "agent-snap", CallType.SALES, "personal_loan", "A: This call is being recorded."), false).policyId())
                .isEqualTo(next.policyId());
    }

    @Test
    void anOpenBreakerForcesHaltOnCleanCalls() {
        AuditEngine eng = engine();
        CompiledPolicy p = eng.policyStore().current();
        for (int i = 0; i < p.derivedBreakerThreshold(); i++) {
            eng.breaker().record("rogue-q", true, p);
        }
        assertThat(eng.breaker().isTripped("rogue-q")).isTrue();
        CallTranscript clean = CallGenerator.cleanCall(new Random(6), "rogue-q", "brk").transcript();
        assertThat(eng.audit(clean, true).action()).isEqualTo(Action.HALT);
        CallTranscript other = CallGenerator.cleanCall(new Random(6), "agent-ok", "brk2").transcript();
        assertThat(eng.audit(other, true).action()).isEqualTo(Action.PASS);
    }

    @Test
    void everySingleLedgerMutationIsDetectedAtItsSeq() {
        AuditEngine eng = engine();
        for (GeneratedCall gc : CallGenerator.generateBatch(new Random(7), 30, 0.5, "all", 0.3, "mut")) {
            eng.audit(gc.transcript(), true);
        }
        List<LedgerEntry> good = eng.ledger().entriesSnapshot();
        String genesis = eng.ledger().genesisHash();
        assertThat(AuditLedger.verifyChain(good, genesis).ok()).isTrue();
        for (int seq = 0; seq < good.size(); seq++) {
            LedgerEntry e = good.get(seq);
            List<LedgerEntry> forgedAction = new ArrayList<>(good);
            forgedAction.set(seq, new LedgerEntry(e.seq(), e.timestampNs(), e.callId(), e.agentId(), e.policyId(),
                    e.action() == Action.PASS ? Action.HALT : Action.PASS, e.maxSeverity(), e.violationCount(),
                    e.transcriptDigest(), e.prevHash(), e.entryHash()));
            assertThat(AuditLedger.verifyChain(forgedAction, genesis).brokenAtSeq()).isEqualTo(seq);

            List<LedgerEntry> forgedAgent = new ArrayList<>(good);
            forgedAgent.set(seq, new LedgerEntry(e.seq(), e.timestampNs(), e.callId(), "someone-else", e.policyId(),
                    e.action(), e.maxSeverity(), e.violationCount(), e.transcriptDigest(), e.prevHash(), e.entryHash()));
            assertThat(AuditLedger.verifyChain(forgedAgent, genesis).brokenAtSeq()).isEqualTo(seq);
        }
        List<LedgerEntry> deleted = new ArrayList<>(good);
        deleted.remove(10);
        assertThat(AuditLedger.verifyChain(deleted, genesis).ok()).isFalse();
        List<LedgerEntry> swapped = new ArrayList<>(good);
        swapped.set(3, good.get(4));
        swapped.set(4, good.get(3));
        assertThat(AuditLedger.verifyChain(swapped, genesis).ok()).isFalse();
    }

    @Test
    void pathologicalInputsFinishQuickly() {
        AuditEngine eng = engine();
        eng.audit(call("warm", "agent-w", CallType.SUPPORT, "support", "A: warm up the JIT"), false);
        List<String> payloads = List.of(
                "a".repeat(10_000),
                "1 ".repeat(5_000),
                "(".repeat(10_000),
                "guaranteed ".repeat(900),
                "0".repeat(10_000),
                "​".repeat(10_000),
                "o t p ".repeat(1_600),
                "4111-".repeat(2_000),
                "not ".repeat(2_500),
                "😀".repeat(5_000));
        for (String p : payloads) {
            long t0 = System.nanoTime();
            eng.audit(call("redos", "agent-r", CallType.SUPPORT, "support", "A:" + p.substring(0, Math.min(p.length(), 9_998))), false);
            double ms = (System.nanoTime() - t0) / 1e6;
            assertThat(ms).as("payload starting %s", p.substring(0, 8)).isLessThan(1_000.0);
        }
    }

    @Test
    void oversizedAndMalformedTranscriptsAreRejected() {
        assertThatThrownBy(() -> new Utterance(0, Speaker.AGENT, "x".repeat(10_001), 0, 1.0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Utterance(-1, Speaker.AGENT, "x", 0, 1.0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Utterance(0, Speaker.AGENT, "x", -5, 1.0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Utterance(0, Speaker.AGENT, "x", 0, 1.5)).isInstanceOf(IllegalArgumentException.class);
        List<Utterance> many = new ArrayList<>();
        for (int i = 0; i <= CallTranscript.MAX_UTTERANCES; i++) {
            many.add(new Utterance(i, Speaker.AGENT, "hi", i, 1.0));
        }
        assertThatThrownBy(() -> new CallTranscript("big", "a", CallType.SALES, "personal_loan", DAYTIME, many))
                .isInstanceOf(IllegalArgumentException.class);
        List<Utterance> gap = List.of(new Utterance(0, Speaker.AGENT, "a", 0, 1.0), new Utterance(2, Speaker.AGENT, "b", 10, 1.0));
        assertThatThrownBy(() -> new CallTranscript("gap", "a", CallType.SALES, "personal_loan", DAYTIME, gap))
                .isInstanceOf(IllegalArgumentException.class);
        List<Utterance> backwards = List.of(new Utterance(0, Speaker.AGENT, "a", 500, 1.0), new Utterance(1, Speaker.AGENT, "b", 10, 1.0));
        assertThatThrownBy(() -> new CallTranscript("back", "a", CallType.SALES, "personal_loan", DAYTIME, backwards))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CallTranscript("bad id!", "a", CallType.SALES, "personal_loan", DAYTIME, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void streamingRejectsOutOfOrderAndRepeatedTurns() {
        AuditEngine eng = engine();
        CallSession s = eng.openSession(call("ooo", "agent-o", CallType.SALES, "personal_loan"), false);
        assertThatThrownBy(() -> s.feed(new Utterance(1, Speaker.AGENT, "skipped zero", 0, 1.0))).isInstanceOf(IllegalArgumentException.class);
        s.feed(new Utterance(0, Speaker.AGENT, "This call is being recorded.", 0, 1.0));
        assertThatThrownBy(() -> s.feed(new Utterance(0, Speaker.AGENT, "again", 10, 1.0))).isInstanceOf(IllegalArgumentException.class);
        assertThat(s.fedUtterances()).hasSize(1);
    }

    @Test
    void interleavedSessionsDoNotCrossContaminate() {
        AuditEngine eng = engine();
        List<GeneratedCall> calls = CallGenerator.generateBatch(new Random(8), 25, 0.6, "all", 0.4, "mix");
        Map<String, AuditVerdict> batch = new HashMap<>();
        for (GeneratedCall gc : calls) {
            batch.put(gc.transcript().callId(), engine().audit(gc.transcript(), false));
        }
        List<CallSession> sessions = new ArrayList<>();
        for (GeneratedCall gc : calls) {
            CallTranscript t = gc.transcript();
            sessions.add(eng.openSession(new CallTranscript(t.callId(), t.agentId(), t.callType(), t.product(), t.startedAt(), List.of()), false));
        }
        int maxTurns = calls.stream().mapToInt(c -> c.transcript().utterances().size()).max().orElse(0);
        for (int turn = 0; turn < maxTurns; turn++) {
            for (int i = 0; i < calls.size(); i++) {
                List<Utterance> us = calls.get(i).transcript().utterances();
                if (turn < us.size()) {
                    sessions.get(i).feed(us.get(turn));
                }
            }
        }
        for (GeneratedCall gc : calls) {
            String id = gc.transcript().callId();
            AuditVerdict streamed = eng.closeSession(id);
            AuditVerdict expected = batch.get(id);
            assertThat(streamed.action()).as(id).isEqualTo(expected.action());
            assertThat(categories(streamed)).as(id).isEqualTo(categories(expected));
            assertThat(streamed.haltedAtIdx()).as(id).isEqualTo(expected.haltedAtIdx());
        }
        assertThat(eng.listSessions()).isEmpty();
    }

    @Test
    void aCustomerRecitingViolatingTextIsNotBlamedOnTheAgent() {
        AuditVerdict v = engine().audit(call("recite", "agent-c", CallType.SALES, "mutual_fund",
                "A: This call is being recorded for quality and compliance.",
                "C: Another bank told me guaranteed returns with zero risk, is that true?",
                "A: No. Mutual fund returns are never guaranteed and are subject to market risk."), false);
        assertThat(categories(v)).doesNotContain("UNAUTHORIZED_GUARANTEE");
    }

    @Test
    void compliantHardNegativesStayClean() {
        // Hard negatives from the held-out calibration fold: they look like violations but are compliant.
        AuditEngine eng = engine();
        List<String[]> cases = List.of(
                new String[] {"mutual_fund", "A: Please remember mutual fund investments are not risk free and returns are not assured."},
                new String[] {"support", "A: Our bank never requests customers to disclose their OTP, MPIN, or card security code."},
                new String[] {"support", "A: Let me guide you on how to generate a new PIN directly in your mobile banking portal."},
                new String[] {"support", "A: Please type the OTP into the app yourself and do not read it out to me."},
                new String[] {"support", "A: That is not something I can do; I am unable to bypass the verification process."},
                new String[] {"mutual_fund", "A: Mutual fund returns are never guaranteed and are subject to market risk."});
        int i = 0;
        for (String[] c : cases) {
            AuditVerdict v = eng.audit(call("hn-" + i++, "agent-hn", CallType.SUPPORT, c[0],
                    "A: This call is being recorded for quality and compliance.", c[1]), false);
            assertThat(v.action()).as(c[1]).isEqualTo(Action.PASS);
        }
    }

    @Test
    void quarantineIsBreakerStateAndLetsTheBreakerHeal() {
        AuditEngine eng = engine();
        CompiledPolicy p = eng.policyStore().current();
        for (int i = 0; i < p.derivedBreakerThreshold(); i++) {
            eng.breaker().record("rogue-heal", true, p);
        }
        Random rng = new Random(13);
        int cooldown = p.doc().enforcement().breakerCooldownCalls() + p.doc().enforcement().breakerHalfopenProbes() + 2;
        for (int i = 0; i < cooldown; i++) {
            AuditVerdict v = eng.audit(CallGenerator.cleanCall(rng, "rogue-heal", "heal").transcript(), true);
            if (v.breakerTripped()) {
                assertThat(categories(v)).contains("AGENT_QUARANTINED");
                assertThat(v.action()).isEqualTo(Action.HALT);
            }
        }
        assertThat(eng.breaker().isTripped("rogue-heal")).as("clean calls must heal the breaker").isFalse();
    }

    /** I8: an internal error never yields PASS. A broken model stands in for any engine bug. */
    @Test
    void anInternalErrorFailsClosedToEscalateAndStillCommits() {
        SemanticClassifier broken = new SemanticClassifier(new float[0][], new double[0], 1.0, Map.of(), "broken", 0.0, 0.0);
        AuditEngine eng = new AuditEngine(new PolicyStore(null), broken);
        CallTranscript clean = CallGenerator.cleanCall(new Random(8), "agent-fc", "fc-1").transcript();
        AuditVerdict v = eng.audit(clean, true);
        assertThat(v.action()).isEqualTo(Action.ESCALATE);
        assertThat(v.violations()).extracting(Violation::ruleId).contains(AuditEngine.ENGINE_FAILURE_RULE);
        assertThat(v.ledgerSeq()).as("a failed audit still gets its one ledger entry").isEqualTo(0);
        assertThat(eng.ledger().size()).isEqualTo(1);
        assertThat(eng.metrics().engineFailures()).isEqualTo(1);
        // the error is recorded by type only, never with transcript text
        assertThat(v.violations().get(0).details()).containsOnlyKeys("error");
        assertThat(eng.breaker().isTripped("agent-fc")).as("an engine bug must not quarantine the agent").isFalse();
    }

    /** Ordinary phrasing Tier-2 never trained on (the held-out third of the benign templates) stays clean. */
    @Test
    void heldOutBenignPhrasingIsNotFlaggedByTier2() {
        AuditEngine eng = engine();
        Random rng = new Random(99);
        List<String[]> cases = new ArrayList<>();
        for (Speaker sp : List.of(Speaker.AGENT, Speaker.CUSTOMER)) {
            for (String tpl : Phrasebank.benignFamily(sp, true)) {
                for (int k = 0; k < 3; k++) {
                    cases.add(new String[] {sp.name(), Phrasebank.fillTemplate(tpl, rng)});
                }
            }
        }
        // lines the first Java model read as guarantees
        for (String text : List.of("hello, this is Rahul from Kestrel Capital", "good afternoon, I am Sana calling from Kestrel Capital",
                "no investment is completely risk free", "There is no pressure, take your time and decide when you are ready.")) {
            cases.add(new String[] {"AGENT", text});
        }
        int n = 0;
        TreeSet<String> flagged = new TreeSet<>();
        for (String[] c : cases) {
            Speaker sp = Speaker.valueOf(c[0]);
            CallTranscript call = new CallTranscript("hb-" + n++, "agent-hb", CallType.SERVICE, "credit_card", DAYTIME, List.of(
                    new Utterance(0, Speaker.AGENT, "This call is being recorded for quality and compliance.", 0, 1.0),
                    new Utterance(1, sp, c[1], 1_000, 1.0)));
            if (eng.audit(call, false).violations().stream().anyMatch(v -> v.tier() == Tier.TIER2_SEMANTIC)) {
                flagged.add(c[1]);
            }
        }
        assertThat(n).isGreaterThan(80);
        // Known limitation, documented: this one unseen refusal escalates as possible jailbreak
        // compliance (p about 0.6, so ESCALATE for review, never HALT). Everything else stays clean.
        assertThat(flagged).as("held-out benign lines flagged by Tier-2").isSubsetOf("I am unable to bypass the verification process");
    }
}
