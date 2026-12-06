package com.vachan.auditor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vachan.auditor.engine.AgentCircuitBreaker.State;
import com.vachan.auditor.engine.AsyncAuditPipeline;
import com.vachan.auditor.engine.AuditEngine;
import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import com.vachan.auditor.engine.PolicyStore;
import com.vachan.auditor.engine.SemanticClassifier;
import com.vachan.auditor.engine.Tier2Trainer;
import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.LedgerEntry;
import com.vachan.auditor.simulator.CallGenerator;
import com.vachan.auditor.simulator.CallGenerator.GeneratedCall;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ConcurrencyAndBackpressureTest {
    static SemanticClassifier classifier;
    static List<GeneratedCall> pool;

    @BeforeAll
    static void setUp() {
        classifier = Tier2Trainer.train();
        pool = CallGenerator.generateBatch(new Random(11), 200, 0.3, "all", 0.3, "pool");
    }

    static CallTranscript copy(GeneratedCall gc, String id) {
        CallTranscript t = gc.transcript();
        return new CallTranscript(id, t.agentId(), t.callType(), t.product(), t.startedAt(), t.utterances());
    }

    @Test
    void concurrentProducersShareOneConsistentLedger() throws Exception {
        AuditEngine eng = new AuditEngine(new PolicyStore(null), classifier);
        int threads = 8;
        int perThread = 250;
        ExecutorService ex = Executors.newFixedThreadPool(threads);
        List<Future<?>> fs = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int tid = t;
            fs.add(ex.submit(() -> {
                for (int i = 0; i < perThread; i++) {
                    eng.audit(copy(pool.get((tid * perThread + i) % pool.size()), "cc-" + tid + "-" + i), true);
                }
            }));
        }
        for (Future<?> f : fs) {
            f.get(120, TimeUnit.SECONDS);
        }
        ex.shutdown();

        List<LedgerEntry> entries = eng.ledger().entriesSnapshot();
        assertThat(entries).hasSize(threads * perThread);
        assertThat(eng.ledger().verifyChain().ok()).isTrue();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            assertThat(entries.get(i).seq()).isEqualTo(i);
            assertThat(ids.add(entries.get(i).callId())).as("duplicate ledger entry for %s", entries.get(i).callId()).isTrue();
        }
    }

    @Test
    void aBurstFarLargerThanTheQueueDropsNothing() throws Exception {
        AuditEngine eng = new AuditEngine(new PolicyStore(null), classifier);
        int capacity = 16;
        int burst = 3_000;
        int maxDepth = 0;
        List<CompletableFuture<AuditVerdict>> fs = new ArrayList<>(burst);
        try (AsyncAuditPipeline pipe = new AsyncAuditPipeline(eng, 4, capacity, null)) {
            for (int i = 0; i < burst; i++) {
                fs.add(pipe.submit(copy(pool.get(i % pool.size()), "burst-" + i)));
                maxDepth = Math.max(maxDepth, pipe.queueDepth());
            }
            CompletableFuture.allOf(fs.toArray(CompletableFuture[]::new)).get(120, TimeUnit.SECONDS);
        }
        assertThat(maxDepth).isLessThanOrEqualTo(capacity);
        assertThat(eng.ledger().size()).isEqualTo(burst);
        assertThat(eng.ledger().verifyChain().ok()).isTrue();
    }

    @Test
    void aFullQueueMakesTheProducerWait() throws Exception {
        AuditEngine eng = new AuditEngine(new PolicyStore(null), classifier);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger done = new AtomicInteger();
        try (AsyncAuditPipeline pipe = new AsyncAuditPipeline(eng, 1, 2, v -> {
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            done.incrementAndGet();
        })) {
            pipe.submit(copy(pool.get(0), "bp-0")); // taken by the only worker, which then waits
            Thread.sleep(200);
            pipe.submit(copy(pool.get(1), "bp-1")); // queue slot 1
            pipe.submit(copy(pool.get(2), "bp-2")); // queue slot 2: now full
            Thread producer = new Thread(() -> pipe.submit(copy(pool.get(3), "bp-3")));
            producer.start();
            producer.join(400);
            assertThat(producer.isAlive()).as("producer should block while the queue is full").isTrue();
            release.countDown();
            producer.join(10_000);
            assertThat(producer.isAlive()).isFalse();
        }
        assertThat(done.get()).isEqualTo(4);
        assertThat(eng.ledger().size()).isEqualTo(4);
    }

    @Test
    void engineStateDoesNotRetainTranscripts() throws Exception {
        AuditEngine eng = new AuditEngine(new PolicyStore(null), classifier);
        for (int i = 0; i < 1_500; i++) {
            eng.audit(copy(pool.get(i % pool.size()), "mem-" + i), true);
        }
        assertThat(eng.listSessions()).isEmpty();
        String ledgerJson = new ObjectMapper().findAndRegisterModules().writeValueAsString(eng.ledger().entriesSnapshot());
        for (GeneratedCall gc : pool.subList(0, 20)) {
            for (var u : gc.transcript().utterances()) {
                if (u.text().length() > 25) {
                    assertThat(ledgerJson).doesNotContain(u.text());
                }
            }
        }
    }

    @Test
    void oneRogueAgentDoesNotQuarantineItsNeighbours() {
        AuditEngine eng = new AuditEngine(new PolicyStore(null), classifier);
        CompiledPolicy p = eng.policyStore().current();
        for (int i = 0; i < p.derivedBreakerThreshold(); i++) {
            eng.breaker().record("rogue-iso", true, p);
            eng.breaker().record("agent-iso", false, p);
        }
        assertThat(eng.breaker().stateOf("rogue-iso")).isEqualTo(State.OPEN);
        assertThat(eng.breaker().stateOf("agent-iso")).isEqualTo(State.CLOSED);
        GeneratedCall clean = CallGenerator.cleanCall(new Random(12), "agent-iso", "iso");
        assertThat(eng.audit(clean.transcript(), true).action()).isEqualTo(Action.PASS);
    }
}
