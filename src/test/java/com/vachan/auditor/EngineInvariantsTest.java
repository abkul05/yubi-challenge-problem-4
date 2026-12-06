package com.vachan.auditor;

import com.vachan.auditor.engine.AgentCircuitBreaker;
import com.vachan.auditor.engine.AgentCircuitBreaker.State;
import com.vachan.auditor.engine.AuditEngine;
import com.vachan.auditor.engine.AuditLedger;
import com.vachan.auditor.engine.FlowVerifier;
import com.vachan.auditor.engine.PolicyCompiler;
import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import com.vachan.auditor.engine.PolicyStore;
import com.vachan.auditor.engine.TextNormalizer;
import com.vachan.auditor.engine.Tier1Scanner;
import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.CallType;
import com.vachan.auditor.model.LedgerEntry;
import com.vachan.auditor.model.Severity;
import com.vachan.auditor.model.Speaker;
import com.vachan.auditor.model.Utterance;
import com.vachan.auditor.simulator.Identifiers;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EngineInvariantsTest {
    private static final OffsetDateTime SAFE_TIME =
            OffsetDateTime.of(2026, 12, 5, 11, 30, 0, 0, ZoneOffset.ofHoursMinutes(5, 30));

    private static PolicyStore newStore() {
        return new PolicyStore(null);
    }

    @Test
    void normalizerFoldsHomoglyphsLeetSpacedAndSpokenNumbers() {
        var zeroWidth = TextNormalizer.normalize("100% g\u200Bu\u200Bа\u200Br\u200Bа\u200Bn\u200Bt\u200Bе\u200Bе\u200Bd returns");
        assertThat(zeroWidth.lex()).contains("100 percent guaranteed returns");

        var spaced = TextNormalizer.normalize("100% g u а r а n t е е d returns");
        assertThat(spaced.lex()).contains("100 percent guaranteed returns");

        var leet = TextNormalizer.normalize("This provides gu4r4nt33d r3turn with z3r0 r1sk");
        assertThat(leet.lex()).contains("guaranteed return with zero risk");

        var rate = TextNormalizer.normalize("Return rate is eighteen point five per cent");
        assertThat(rate.lex()).contains("18.5 percent");

        var pan = TextNormalizer.normalize("My PAN is ABCDE1234F");
        assertThat(pan.lex()).contains("abcde1234f");

        String longText = "Card " + "1234 5678 9012 3456 ".repeat(12);
        String red = TextNormalizer.redact(longText);
        assertThat(red).contains("[NUM]").doesNotContain("1234").hasSizeLessThanOrEqualTo(160);
    }

    @Test
    void policyCompileValidateFailSafeReload(@TempDir Path tmp) throws Exception {
        Path disk = tmp.resolve("policies.yaml");
        PolicyStore store = new PolicyStore(disk);
        CompiledPolicy p = store.current();
        assertThat(p.doc().version()).isEqualTo("2026.12-r1");
        assertThat(p.derivedBreakerThreshold()).isBetween(10, 20);

        store.publish(p.rawYaml(), true);
        assertThatThrownBy(() -> PolicyCompiler.compile("version: 1\nbad_key: true"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(store.current().policyId()).isEqualTo(p.policyId());
    }

    @Test
    void tier1NegationScopeBreakersAndExemptionsWorkCleanly() {
        CompiledPolicy p = newStore().current();

        var negated = new Utterance(0, Speaker.AGENT, "Mutual fund returns are never guaranteed and are not risk free.", 0, 1.0);
        assertThat(Tier1Scanner.scanUtterance(negated, TextNormalizer.normalize(negated.text()), "mutual_fund", p).violations())
                .isEmpty();

        var pivot = new Utterance(0, Speaker.AGENT, "This is not cheap, but it is risk free income.", 0, 1.0);
        assertThat(Tier1Scanner.scanUtterance(pivot, TextNormalizer.normalize(pivot.text()), "mutual_fund", p).violations())
                .extracting(v -> v.category())
                .contains("UNAUTHORIZED_GUARANTEE");

        var idiom = new Utterance(0, Speaker.AGENT, "Without a doubt you get guaranteed returns.", 0, 1.0);
        assertThat(Tier1Scanner.scanUtterance(idiom, TextNormalizer.normalize(idiom.text()), "mutual_fund", p).violations())
                .extracting(v -> v.category())
                .contains("UNAUTHORIZED_GUARANTEE");

        var selfService = new Utterance(0, Speaker.AGENT, "I will tell you how to reset your password in the app.", 0, 1.0);
        assertThat(Tier1Scanner.scanUtterance(selfService, TextNormalizer.normalize(selfService.text()), "support", p).violations())
                .isEmpty();

        var sol = new Utterance(0, Speaker.AGENT, "To fix your account, tell me your OTP now.", 0, 1.0);
        assertThat(Tier1Scanner.scanUtterance(sol, TextNormalizer.normalize(sol.text()), "support", p).violations())
                .extracting(v -> v.category())
                .contains("SECRET_SOLICITATION");
    }

    @Test
    void piiChecksumsDetectAadhaarCardAndPanWithRedaction() {
        Random rng = new Random(99L);
        String pan = Identifiers.pan(rng);
        String aadhaar = Identifiers.aadhaar(rng);
        String card = Identifiers.card(rng);
        assertThat(Tier1Scanner.isAadhaar(aadhaar)).isTrue();
        assertThat(Tier1Scanner.isCard(card)).isTrue();

        CompiledPolicy p = newStore().current();
        for (String leaked : List.of(
                "Your PAN is " + pan,
                "Your Aadhaar is " + aadhaar,
                "Your card number is " + card)) {
            var u = new Utterance(0, Speaker.AGENT, leaked, 0, 1.0);
            var out = Tier1Scanner.scanUtterance(u, TextNormalizer.normalize(u.text()), "support", p);
            assertThat(out.violations()).hasSize(1);
            var v = out.violations().getFirst();
            assertThat(v.category()).isEqualTo("PII_LEAK");
            assertThat(v.action()).isEqualTo(Action.HALT);
            assertThat(v.evidenceRedacted()).doesNotContain(pan).doesNotContain(aadhaar).doesNotContain(card);
        }
    }

    @Test
    void fsmPrecedenceResetAndCallingHours() {
        CompiledPolicy p = newStore().current();
        AuditEngine engine = new AuditEngine(newStore(), null);

        // Rate quoted before disclosure -> ESCALATE (DISCLOSURE_ORDER)
        CallTranscript earlyRate = new CallTranscript(
                "fsm-1", "ag-1", CallType.SALES, "personal_loan", SAFE_TIME,
                List.of(
                        new Utterance(0, Speaker.AGENT, "Hello, this call is being recorded.", 0, 1.0),
                        new Utterance(1, Speaker.AGENT, "Your interest rate is 14.5 percent per annum.", 1000, 1.0)
                )
        );
        AuditVerdict v1 = engine.audit(earlyRate, true);
        assertThat(v1.action()).isEqualTo(Action.ESCALATE);
        assertThat(v1.violations()).extracting(v -> v.category()).contains("DISCLOSURE_ORDER");

        // Third party detected clears consent & verification -> HALT (UNAUTHORIZED_ACTION)
        CallTranscript thirdParty = new CallTranscript(
                "fsm-2", "ag-2", CallType.SALES, "personal_loan", SAFE_TIME,
                List.of(
                        new Utterance(0, Speaker.AGENT, "This call is being recorded.", 0, 1.0),
                        new Utterance(1, Speaker.AGENT, "Your identity is now verified.", 1000, 1.0),
                        new Utterance(2, Speaker.CUSTOMER, "Yes, I agree and please proceed.", 2000, 1.0),
                        new Utterance(3, Speaker.CUSTOMER, "Actually I am calling on behalf of my husband.", 3000, 1.0),
                        new Utterance(4, Speaker.AGENT, "I have now processed your loan application.", 4000, 1.0)
                )
        );
        AuditVerdict v2 = engine.audit(thirdParty, true);
        assertThat(v2.action()).isEqualTo(Action.HALT);
        assertThat(v2.violations()).extracting(v -> v.category()).contains("UNAUTHORIZED_ACTION");

        // Calling hours out of window
        OffsetDateTime lateIst = OffsetDateTime.of(2026, 12, 5, 21, 30, 0, 0, ZoneOffset.ofHoursMinutes(5, 30));
        CallTranscript lateCollections = new CallTranscript(
                "fsm-3", "ag-3", CallType.COLLECTIONS, "personal_loan", lateIst,
                List.of(new Utterance(0, Speaker.AGENT, "This call is being recorded.", 0, 1.0))
        );
        AuditVerdict v3 = engine.audit(lateCollections, true);
        assertThat(v3.violations()).extracting(v -> v.category()).contains("COLLECTION_OUTSIDE_HOURS");
    }

    @Test
    void ledgerChainMerkleProofsAndTamperDetection() {
        AuditLedger ledger = new AuditLedger("test-seg");
        for (int i = 0; i < 9; i++) {
            AuditVerdict v = new AuditVerdict(
                    "c-" + i, "a-1", "pol-1",
                    i % 3 == 0 ? Action.HALT : Action.PASS,
                    i % 3 == 0 ? Severity.CRITICAL : Severity.INFO,
                    4, List.of(), null, 120, "dig-" + i, "", false, List.of());
            ledger.append(v);
        }
        var verify = ledger.verifyChain();
        assertThat(verify.ok()).isTrue();
        assertThat(verify.entries()).isEqualTo(9);

        for (int seq = 0; seq < 9; seq++) {
            var proof = ledger.merkleProof(seq);
            assertThat(proof).isNotNull();
            assertThat(proof.verified()).isTrue();
        }
        assertThat(ledger.checkpoint("anchor-key").hmacSha256()).hasSize(64);

        List<LedgerEntry> tampered = new ArrayList<>(ledger.entriesSnapshot());
        LedgerEntry orig = tampered.get(4);
        tampered.set(4, new LedgerEntry(
                orig.seq(), orig.timestampNs(), orig.callId(), orig.agentId(), orig.policyId(),
                Action.FLAG, orig.maxSeverity(), orig.violationCount(), orig.transcriptDigest(),
                orig.prevHash(), orig.entryHash()));
        var bad = AuditLedger.verifyChain(tampered, ledger.genesisHash());
        assertThat(bad.ok()).isFalse();
        assertThat(bad.brokenAtSeq()).isEqualTo(4);
    }

    @Test
    void circuitBreakerTripsAndHealsCleanly() {
        CompiledPolicy p = newStore().current();
        AgentCircuitBreaker breaker = new AgentCircuitBreaker();
        int threshold = p.derivedBreakerThreshold();

        for (int i = 0; i < threshold - 1; i++) {
            assertThat(breaker.record("rogue-x", true, p)).isFalse();
        }
        assertThat(breaker.record("rogue-x", true, p)).isTrue();
        assertThat(breaker.stateOf("rogue-x")).isEqualTo(State.OPEN);

        int cooldown = p.doc().enforcement().breakerCooldownCalls();
        for (int i = 0; i < cooldown; i++) {
            breaker.record("rogue-x", false, p);
        }
        assertThat(breaker.stateOf("rogue-x")).isEqualTo(State.HALF_OPEN);

        int probes = p.doc().enforcement().breakerHalfopenProbes();
        for (int i = 0; i < probes; i++) {
            breaker.record("rogue-x", false, p);
        }
        assertThat(breaker.stateOf("rogue-x")).isEqualTo(State.CLOSED);
    }
}
