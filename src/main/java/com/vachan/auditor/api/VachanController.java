package com.vachan.auditor.api;

import com.vachan.auditor.engine.AuditEngine;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.CallType;
import com.vachan.auditor.model.StreamDecision;
import com.vachan.auditor.model.Utterance;
import com.vachan.auditor.service.AuditorService;
import com.vachan.auditor.service.AuditorService.SessionHaltedConflictException;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** REST and SSE endpoints powering the VACHAN voice compliance auditor and React console. */
@RestController
public class VachanController {
    private final AuditorService service;
    private final AuditEngine engine;
    private final ScheduledExecutorService sseScheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "vachan-sse");
        t.setDaemon(true);
        return t;
    });

    public VachanController(AuditorService service, AuditEngine engine) {
        this.service = service;
        this.engine = engine;
    }

    @PreDestroy
    public void shutdown() {
        sseScheduler.shutdownNow();
    }

    @GetMapping("/healthz")
    public Map<String, Object> healthz() {
        return service.health();
    }

    @GetMapping("/v1/overview")
    public Map<String, Object> overview() {
        return service.overview();
    }

    @GetMapping("/v1/metrics")
    public Object metrics() {
        return service.overview().get("metrics");
    }

    @GetMapping(value = "/v1/stream/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");

        SseEmitter emitter = new SseEmitter(0L);
        AtomicBoolean closed = new AtomicBoolean(false);
        ScheduledFuture<?>[] handle = new ScheduledFuture<?>[1];

        Runnable cleanup = () -> {
            if (closed.compareAndSet(false, true) && handle[0] != null) {
                handle[0].cancel(false);
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            emitter.complete();
        });
        emitter.onError(ex -> cleanup.run());

        handle[0] = sseScheduler.scheduleAtFixedRate(() -> {
            if (closed.get()) {
                return;
            }
            try {
                emitter.send(SseEmitter.event()
                        .name("snapshot")
                        .data(service.overview(), MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException ex) {
                cleanup.run();
            }
        }, 0L, 750L, TimeUnit.MILLISECONDS);

        return emitter;
    }

    @PostMapping("/v1/audit")
    public AuditVerdict audit(@RequestBody CallTranscript transcript) {
        return service.auditAndRecord(transcript, null);
    }

    @PostMapping("/v1/audit/parity")
    public Map<String, Object> auditParity(@RequestBody CallTranscript transcript) {
        return service.checkParity(transcript);
    }

    public record InspectRequest(String text, String speaker, String product, String call_type) {}

    @PostMapping("/v1/inspect/utterance")
    public Map<String, Object> inspectUtterance(@RequestBody InspectRequest req) {
        if (req == null || req.text() == null) {
            throw new IllegalArgumentException("text is required");
        }
        return service.inspectUtterance(req.text(), req.speaker(), req.product(), req.call_type());
    }

    @GetMapping("/v1/presets")
    public List<Map<String, Object>> presets(@RequestParam(required = false) Long seed) {
        return service.presets(seed);
    }

    // ------------------------------------------------------------- streaming sessions

    public record SessionOpenRequest(
            String call_id,
            String agent_id,
            CallType call_type,
            String product,
            OffsetDateTime started_at,
            Boolean strict_halt
    ) {}

    @GetMapping("/v1/sessions")
    public List<Map<String, Object>> listSessions() {
        return service.listSessions();
    }

    @PostMapping("/v1/sessions")
    public Map<String, Object> openSession(
            @RequestBody SessionOpenRequest req,
            @RequestParam(name = "strict_halt", required = false) Boolean queryStrict
    ) {
        if (req == null) {
            throw new IllegalArgumentException("Request body is required");
        }
        boolean strict = req.strict_halt() != null
                ? req.strict_halt()
                : (queryStrict != null ? queryStrict : true);
        CallTranscript header = new CallTranscript(
                req.call_id(),
                req.agent_id(),
                req.call_type(),
                req.product(),
                req.started_at(),
                List.of()
        );
        return service.openSession(header, strict);
    }

    @GetMapping("/v1/sessions/{callId}")
    public Map<String, Object> getSession(@PathVariable String callId) {
        Map<String, Object> state = service.getSessionState(callId);
        if (state == null) {
            throw new NoSuchElementException("Unknown session: " + callId);
        }
        return state;
    }

    @DeleteMapping("/v1/sessions/{callId}")
    public Map<String, Object> deleteSession(@PathVariable String callId) {
        if (!service.deleteSession(callId)) {
            throw new NoSuchElementException("Unknown session: " + callId);
        }
        return Map.of("deleted", true, "call_id", callId);
    }

    @PostMapping("/v1/sessions/{callId}/utterances")
    public StreamDecision feedUtterance(@PathVariable String callId, @RequestBody Utterance utterance) {
        if (engine.getSession(callId) == null) {
            throw new NoSuchElementException("Unknown session: " + callId);
        }
        StreamDecision dec = service.feedSession(callId, utterance);
        if (dec == null) {
            throw new NoSuchElementException("Unknown session: " + callId);
        }
        return dec;
    }

    @PostMapping("/v1/sessions/{callId}/close")
    public AuditVerdict closeSession(@PathVariable String callId) {
        AuditVerdict verdict = service.closeSession(callId);
        if (verdict == null) {
            throw new NoSuchElementException("Unknown session: " + callId);
        }
        return verdict;
    }

    // ------------------------------------------------------------- verdicts

    @GetMapping("/v1/verdicts/recent")
    public List<Map<String, Object>> recentVerdicts(
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "") String action,
            @RequestParam(defaultValue = "") String q
    ) {
        return service.recentVerdicts(limit, action, q);
    }

    @GetMapping("/v1/verdicts/{callId}")
    public Map<String, Object> verdictDetail(@PathVariable String callId) {
        Map<String, Object> detail = service.verdictDetail(callId);
        if (detail == null) {
            throw new NoSuchElementException("Unknown verdict for call_id: " + callId);
        }
        return detail;
    }

    // ------------------------------------------------------------- ledger

    @GetMapping("/v1/ledger/verify")
    public Map<String, Object> ledgerVerify() {
        return service.ledgerVerify();
    }

    @GetMapping("/v1/ledger/entries")
    public Map<String, Object> ledgerEntries(
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "") String action,
            @RequestParam(defaultValue = "") String q
    ) {
        return service.ledgerEntries(limit, offset, action, q);
    }

    @GetMapping("/v1/ledger/proof/{seq}")
    public Map<String, Object> ledgerProof(@PathVariable int seq) {
        Map<String, Object> proof = service.ledgerProof(seq);
        if (proof == null) {
            throw new NoSuchElementException("Ledger entry seq out of range: " + seq);
        }
        return proof;
    }

    public record TamperRequest(Integer seq) {}

    @PostMapping("/v1/ledger/tamper-drill")
    public Map<String, Object> tamperDrill(@RequestBody(required = false) TamperRequest req) {
        return service.tamperDrill(req == null ? null : req.seq());
    }

    @PostMapping("/v1/ledger/checkpoint")
    public Map<String, Object> checkpoint() {
        return service.checkpoint();
    }

    // ------------------------------------------------------------- policy

    public record YamlBody(String yaml_text) {}

    @GetMapping("/v1/policy")
    public Map<String, Object> policyInfo() {
        return service.policyInfo();
    }

    @PostMapping("/v1/policy/validate")
    public Map<String, Object> validatePolicy(@RequestBody YamlBody body) {
        return service.validatePolicy(body == null ? "" : body.yaml_text());
    }

    @PostMapping("/v1/policy/publish")
    public Map<String, Object> publishPolicy(@RequestBody YamlBody body) {
        if (body == null || body.yaml_text() == null) {
            throw new IllegalArgumentException("yaml_text is required");
        }
        return service.publishPolicy(body.yaml_text());
    }

    @PostMapping("/v1/policy/reload")
    public Map<String, Object> reloadPolicy() {
        return service.reloadPolicy();
    }

    @PostMapping("/v1/policy/reset")
    public Map<String, Object> resetPolicy() {
        return service.resetPolicy();
    }

    // ------------------------------------------------------------- breakers

    public record DrillRequest(String agent_id, String mode, Integer count) {}

    @GetMapping("/v1/breakers")
    public Map<String, Object> breakers() {
        return service.breakerFleet();
    }

    @PostMapping("/v1/breakers/drill")
    public Map<String, Object> breakerDrill(@RequestBody DrillRequest req) {
        String aid = req == null ? "agent-drill" : req.agent_id();
        String mode = req == null || req.mode() == null ? "trip" : req.mode();
        int count = req == null || req.count() == null ? 20 : req.count();
        return service.breakerDrill(aid, mode, count);
    }

    // ------------------------------------------------------------- simulator / traffic / benchmark

    @PostMapping("/v1/simulate")
    public Map<String, Object> simulate(
            @RequestParam(defaultValue = "200") int n,
            @RequestParam(name = "violation_rate", defaultValue = "0.2") double violationRate,
            @RequestParam(required = false) Long seed,
            @RequestParam(defaultValue = "all") String family,
            @RequestParam(name = "obfuscation_rate", defaultValue = "0.3") double obfuscationRate
    ) {
        return service.simulate(n, violationRate, seed, family, obfuscationRate);
    }

    public record TrafficConfig(
            Double rate_cps,
            Double violation_rate,
            Double obfuscation_rate,
            Double rogue_share
    ) {}

    @PostMapping("/v1/traffic/start")
    public Map<String, Object> trafficStart(@RequestBody(required = false) TrafficConfig cfg) {
        double rate = cfg == null || cfg.rate_cps() == null ? 12.0 : cfg.rate_cps();
        double vRate = cfg == null || cfg.violation_rate() == null ? 0.20 : cfg.violation_rate();
        double obf = cfg == null || cfg.obfuscation_rate() == null ? 0.30 : cfg.obfuscation_rate();
        double rogue = cfg == null || cfg.rogue_share() == null ? 0.10 : cfg.rogue_share();
        return service.startTraffic(rate, vRate, obf, rogue);
    }

    @PostMapping("/v1/traffic/stop")
    public Map<String, Object> trafficStop() {
        return service.stopTraffic();
    }

    @GetMapping("/v1/benchmark/report")
    public Map<String, Object> benchmarkReport() {
        return service.benchmarkStatus();
    }

    public record BenchmarkStartRequest(Integer calls, Integer eval_calls, Integer burst_calls) {}

    @PostMapping("/v1/benchmark/run")
    public Map<String, Object> benchmarkRun(@RequestBody(required = false) BenchmarkStartRequest req) {
        int c = req == null || req.calls() == null ? 2000 : req.calls();
        int ev = req == null || req.eval_calls() == null ? 600 : req.eval_calls();
        int bu = req == null || req.burst_calls() == null ? 1000 : req.burst_calls();
        return service.startBenchmark(c, ev, bu);
    }
}
