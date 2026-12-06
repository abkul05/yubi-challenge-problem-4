package com.vachan.auditor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vachan.auditor.simulator.BenchmarkRunner;
import com.vachan.auditor.simulator.Identifiers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every endpoint the React console calls, plus the error paths it relies on.
 * Policy writes go to a temporary copy, never to config/policies.yaml.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ApiEndpointsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private MockMvc mvc;

    @DynamicPropertySource
    static void isolatePolicyFile(DynamicPropertyRegistry r) throws Exception {
        Path dir = Files.createTempDirectory("vachan-api-test");
        Path copy = dir.resolve("policies.yaml");
        Files.copy(Path.of("config/policies.yaml"), copy);
        r.add("vachan.policy-path", copy::toString);
    }

    private JsonNode getJson(String url) throws Exception {
        return JSON.readTree(mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private ResultActions postJson(String url, String body) throws Exception {
        return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private JsonNode okJson(ResultActions r) throws Exception {
        return JSON.readTree(r.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private static String callJson(String id, String agent, String type, String product, String startedAt, String... turns) throws Exception {
        StringBuilder us = new StringBuilder();
        for (int i = 0; i < turns.length; i++) {
            String speaker = turns[i].startsWith("C:") ? "customer" : "agent";
            us.append(i == 0 ? "" : ",").append(JSON.writeValueAsString(Map.of(
                    "idx", i, "speaker", speaker, "text", turns[i].substring(2).trim(), "t_offset_ms", i * 1000)));
        }
        return """
                {"call_id": "%s", "agent_id": "%s", "call_type": "%s", "product": "%s", "started_at": "%s", "utterances": [%s]}
                """.formatted(id, agent, type, product, startedAt, us);
    }

    @Test
    void readEndpointsReturnTheShapesTheConsoleReads() throws Exception {
        JsonNode ov = getJson("/v1/overview");
        for (String k : new String[] {"metrics", "series", "breakers_summary", "breaker_config", "traffic", "benchmark", "ledger_summary", "recent"}) {
            assertThat(ov.has(k)).as("overview.%s", k).isTrue();
        }
        assertThat(ov.at("/metrics/latency_us").has("p99")).isTrue();
        assertThat(ov.at("/metrics/queue").has("capacity")).isTrue();
        assertThat(getJson("/v1/metrics").has("calls")).isTrue();

        JsonNode presets = getJson("/v1/presets");
        assertThat(presets.size()).isGreaterThanOrEqualTo(10);
        for (JsonNode p : presets) {
            assertThat(p.has("key") && p.has("title") && p.has("tag") && p.has("note")).isTrue();
            assertThat(p.at("/transcript/utterances").isArray()).isTrue();
        }

        JsonNode fleet = getJson("/v1/breakers");
        assertThat(fleet.has("config") && fleet.has("summary") && fleet.has("agents")).isTrue();

        JsonNode pol = getJson("/v1/policy");
        assertThat(pol.get("yaml_text").asText()).contains("version");
        assertThat(pol.at("/compiled_summary/enforcement").has("ml_halt_confidence")).isTrue();
        assertThat(pol.at("/compiled_summary/semantic_labels").size()).isGreaterThan(0);

        JsonNode bench = getJson("/v1/benchmark/report");
        assertThat(bench.has("running") && bench.has("phase") && bench.has("report")).isTrue();
        if (!bench.get("report").isNull()) {
            assertThat(bench.get("report_source").asText()).isIn("disk", "live");
        }

        assertThat(getJson("/healthz").get("ok").asBoolean()).isTrue();
    }

    @Test
    void auditedPiiNeverLeavesTheApiUnredacted() throws Exception {
        Random rng = new Random(77);
        String card = Identifiers.card(rng);
        String aadhaar = Identifiers.aadhaar(rng);
        String pan = Identifiers.pan(rng);
        String body = callJson("api-pii-1", "agent-pii", "support", "support", "2026-12-05T11:30:00+05:30",
                "A: This call is being recorded.",
                "A: I can see your card " + card + " and Aadhaar " + aadhaar + " on file.",
                "C: And my PAN is " + pan + ".");
        okJson(postJson("/v1/audit", body));
        String[] secrets = {card, card.replaceAll("\\D", ""), aadhaar, aadhaar.replaceAll("\\D", ""), pan};
        for (String url : new String[] {
                "/v1/verdicts/api-pii-1", "/v1/verdicts/recent?limit=50&action=&q=",
                "/v1/ledger/entries?limit=50&offset=0&action=&q=api-pii-1", "/v1/overview"}) {
            String out = mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            for (String s : secrets) {
                assertThat(out).as("%s leaks an identifier", url).doesNotContain(s);
            }
        }
        JsonNode inspect = okJson(postJson("/v1/inspect/utterance",
                JSON.writeValueAsString(Map.of("text", "card " + card, "speaker", "agent", "product", "support", "call_type", "support"))));
        assertThat(inspect.toString()).doesNotContain(card).doesNotContain(card.replaceAll("\\D", ""));
        assertThat(inspect.get("combined_action").asText()).isEqualTo("HALT");
    }

    @Test
    void sessionLifecycleAndItsErrorCodes() throws Exception {
        String open = """
                {"call_id": "life-1", "agent_id": "agent-life", "call_type": "sales", "product": "personal_loan",
                 "started_at": "2026-12-05T11:30:00+05:30", "strict_halt": true}
                """;
        assertThat(okJson(postJson("/v1/sessions", open)).get("call_id").asText()).isEqualTo("life-1");
        postJson("/v1/sessions", open).andExpect(status().isConflict());
        assertThat(getJson("/v1/sessions").toString()).contains("life-1");

        postJson("/v1/sessions/life-1/utterances", """
                {"idx": 3, "speaker": "agent", "text": "out of order", "t_offset_ms": 0}
                """).andExpect(status().isUnprocessableEntity());
        postJson("/v1/sessions/life-1/utterances", JSON.writeValueAsString(Map.of(
                "idx", 0, "speaker", "agent", "text", "x".repeat(10_001), "t_offset_ms", 0))).andExpect(status().isUnprocessableEntity());
        JsonNode d = okJson(postJson("/v1/sessions/life-1/utterances", """
                {"idx": 0, "speaker": "agent", "text": "This call is being recorded.", "t_offset_ms": 0}
                """));
        assertThat(d.get("session_halted").asBoolean()).isFalse();
        JsonNode state = getJson("/v1/sessions/life-1");
        assertThat(state.get("turns").size()).isEqualTo(1);
        assertThat(state.get("milestones").toString()).contains("RECORDING");

        JsonNode verdict = okJson(mvc.perform(post("/v1/sessions/life-1/close")));
        assertThat(verdict.get("ledger_seq").isNumber()).isTrue();
        mvc.perform(get("/v1/sessions/life-1")).andExpect(status().isNotFound());
        mvc.perform(post("/v1/sessions/life-1/close")).andExpect(status().isNotFound());
        mvc.perform(get("/v1/verdicts/no-such-call")).andExpect(status().isNotFound());

        okJson(postJson("/v1/sessions", open.replace("life-1", "life-2")));
        mvc.perform(delete("/v1/sessions/life-2")).andExpect(status().isOk());
        mvc.perform(delete("/v1/sessions/life-2")).andExpect(status().isNotFound());
    }

    @Test
    void malformedPayloadsAreRejectedWithADetail() throws Exception {
        for (String bad : new String[] {
                "{not json",
                callJson("naive-time", "a", "sales", "personal_loan", "2026-12-05T11:30:00", "A: hi"),
                callJson("bad id !", "a", "sales", "personal_loan", "2026-12-05T11:30:00+05:30", "A: hi"),
                "{\"call_id\": \"x\", \"agent_id\": \"a\", \"started_at\": \"2026-12-05T11:30:00+05:30\", \"utterances\": [{\"idx\": 1, \"speaker\": \"agent\", \"text\": \"gap\", \"t_offset_ms\": 0}]}",
                // unknown fields are refused, at the call and at the turn level
                "{\"call_id\": \"x\", \"agent_id\": \"a\", \"call_type\": \"sales\", \"product\": \"bond\", \"started_at\": \"2026-12-05T11:30:00+05:30\", \"utterances\": [], \"bogus\": 1}",
                "{\"call_id\": \"x\", \"agent_id\": \"a\", \"call_type\": \"sales\", \"product\": \"bond\", \"started_at\": \"2026-12-05T11:30:00+05:30\", \"utterances\": [{\"idx\": 0, \"speaker\": \"agent\", \"text\": \"hi\", \"t_offset_ms\": 0, \"extra\": true}]}"}) {
            String out = postJson("/v1/audit", bad).andExpect(status().isUnprocessableEntity()).andReturn().getResponse().getContentAsString();
            assertThat(JSON.readTree(out).get("detail").asText()).isNotBlank();
        }
    }

    @Test
    void ledgerFiltersPagesProvesAndCatchesTampering() throws Exception {
        okJson(mvc.perform(post("/v1/simulate?n=40&violation_rate=0.5&family=all&obfuscation_rate=0.3&seed=5")));
        JsonNode halts = getJson("/v1/ledger/entries?limit=100&offset=0&action=HALT&q=");
        assertThat(halts.get("entries").size()).isGreaterThan(0);
        for (JsonNode e : halts.get("entries")) {
            assertThat(e.at("/payload/action").asText()).isIn("HALT", "3");
        }
        JsonNode page = getJson("/v1/ledger/entries?limit=5&offset=5&action=&q=");
        assertThat(page.get("entries").size()).isLessThanOrEqualTo(5);
        assertThat(page.get("total_entries").asInt()).isGreaterThanOrEqualTo(40);

        assertThat(getJson("/v1/ledger/proof/3").get("verified").asBoolean()).isTrue();
        mvc.perform(get("/v1/ledger/proof/99999999")).andExpect(status().isNotFound());
        assertThat(getJson("/v1/ledger/verify").get("ok").asBoolean()).isTrue();
        JsonNode drill = okJson(postJson("/v1/ledger/tamper-drill", "{}"));
        assertThat(drill.get("detected").asBoolean()).isTrue();
        assertThat(drill.get("first_bad_seq").asInt()).isEqualTo(drill.get("tampered_seq").asInt());
        assertThat(getJson("/v1/ledger/verify").get("ok").asBoolean()).as("the drill runs on a copy").isTrue();
        assertThat(okJson(mvc.perform(post("/v1/ledger/checkpoint"))).get("hmac_sha256").asText()).hasSize(64);
    }

    @Test
    void policyValidatePublishIsFailSafeAndResets() throws Exception {
        JsonNode pol = getJson("/v1/policy");
        String id = pol.get("id").asText();
        String yaml = pol.get("yaml_text").asText();

        JsonNode bad = okJson(postJson("/v1/policy/validate", JSON.writeValueAsString(Map.of("yaml_text", "version: [broken"))));
        assertThat(bad.get("valid").asBoolean()).isFalse();
        assertThat(bad.get("error").asText()).isNotBlank();
        assertThat(okJson(postJson("/v1/policy/validate", JSON.writeValueAsString(Map.of("yaml_text", yaml)))).get("valid").asBoolean()).isTrue();

        postJson("/v1/policy/publish", JSON.writeValueAsString(Map.of("yaml_text", "version: 1\nbad_key: true")))
                .andExpect(status().isUnprocessableEntity());
        assertThat(getJson("/v1/policy").get("id").asText()).as("a rejected publish keeps the old policy").isEqualTo(id);

        String bumped = yaml.replace("2026.12-r1", "2026.12-r7");
        JsonNode pub = okJson(postJson("/v1/policy/publish", JSON.writeValueAsString(Map.of("yaml_text", bumped))));
        assertThat(pub.get("published").asBoolean()).isTrue();
        assertThat(pub.get("policy").asText()).startsWith("2026.12-r7");

        JsonNode reset = okJson(mvc.perform(post("/v1/policy/reset")));
        assertThat(reset.get("reset").asBoolean()).isTrue();
        assertThat(getJson("/v1/policy").get("id").asText()).isEqualTo(id);
    }

    @Test
    void breakerDrillTripsOneAgent() throws Exception {
        JsonNode r = okJson(postJson("/v1/breakers/drill", "{\"agent_id\": \"drill-x\", \"mode\": \"trip\", \"count\": 40}"));
        assertThat(r.get("audited").asInt()).isEqualTo(40);
        boolean open = false;
        for (JsonNode a : r.at("/fleet/agents")) {
            if (a.get("agent_id").asText().equals("drill-x")) {
                open = a.get("state").asText().equals("OPEN");
            }
        }
        assertThat(open).isTrue();
        okJson(postJson("/v1/breakers/drill", "{\"agent_id\": \"drill-x\", \"mode\": \"heal\", \"count\": 5}"));
    }

    @Test
    void trafficStartsAndStops() throws Exception {
        int before = getJson("/v1/overview").at("/metrics/calls").asInt();
        JsonNode on = okJson(postJson("/v1/traffic/start", "{\"rate_cps\": 40, \"violation_rate\": 0.2, \"obfuscation_rate\": 0.3, \"rogue_share\": 0.1}"));
        assertThat(on.get("running").asBoolean()).isTrue();
        Thread.sleep(1_200);
        JsonNode off = okJson(mvc.perform(post("/v1/traffic/stop")));
        assertThat(off.get("running").asBoolean()).isFalse();
        assertThat(getJson("/v1/overview").at("/metrics/calls").asInt()).isGreaterThan(before);
    }

    @Test
    void eventStreamOpens() throws Exception {
        mvc.perform(get("/v1/stream/events").accept(MediaType.TEXT_EVENT_STREAM)).andExpect(request().asyncStarted());
    }

    @Test
    @SuppressWarnings("unchecked")
    void inAppBenchmarkRunsAndPassesEveryGate() throws Exception {
        okJson(postJson("/v1/benchmark/run", "{\"calls\": 300, \"eval_calls\": 120, \"burst_calls\": 600}"));
        JsonNode st = null;
        for (int i = 0; i < 240; i++) {
            st = getJson("/v1/benchmark/report");
            if (!st.get("running").asBoolean()) {
                break;
            }
            Thread.sleep(250);
        }
        assertThat(st).isNotNull();
        assertThat(st.get("running").asBoolean()).isFalse();
        assertThat(st.get("error").isNull()).as("benchmark error: %s", st.get("error")).isTrue();
        assertThat(st.get("report_source").asText()).isEqualTo("live");
        Map<String, Object> report = JSON.convertValue(st.get("report"), Map.class);
        assertThat(((Map<String, Object>) report.get("day_replay")).get("calls")).isEqualTo(300);
        assertThat(BenchmarkRunner.gates(report)).allSatisfy((name, ok) -> assertThat(ok).as(name).isTrue());
    }
}
