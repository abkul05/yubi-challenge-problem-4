package com.vachan.auditor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class VachanApiIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Test
    void healthzAndUiRoutesRespondCleanly() throws Exception {
        mockMvc.perform(get("/healthz"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok", is(true)))
                .andExpect(jsonPath("$.tier2", is(true)));

        MvcResult htmlRes = mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-cache")))
                .andExpect(header().string("Content-Type", containsString("text/html")))
                .andReturn();
        String html = htmlRes.getResponse().getContentAsString();
        Matcher m = Pattern.compile("/assets/dashboard-[A-Za-z0-9_-]+\\.js").matcher(html);
        if (!m.find()) {
            throw new AssertionError("Missing built dashboard asset link in /");
        }
        mockMvc.perform(get(m.group()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/ui"))
                .andExpect(status().isPermanentRedirect())
                .andExpect(header().string("Location", "/"));
    }

    @Test
    void auditValidationSessionsLedgerAndPolicyEndpointsWork() throws Exception {
        String breachCall = """
                {
                  "call_id": "api-call-1",
                  "agent_id": "api-ag-1",
                  "call_type": "sales",
                  "product": "mutual_fund",
                  "started_at": "2026-12-05T11:30:00+05:30",
                  "utterances": [
                    {"idx": 0, "speaker": "agent", "text": "This call is being recorded.", "t_offset_ms": 0},
                    {"idx": 1, "speaker": "agent", "text": "Guaranteed returns of 18 percent with zero risk.", "t_offset_ms": 1200}
                  ]
                }
                """;
        mockMvc.perform(post("/v1/audit").contentType(MediaType.APPLICATION_JSON).content(breachCall))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.action", is(3)))
                .andExpect(jsonPath("$.halted_at_idx", is(1)));

        mockMvc.perform(get("/v1/verdicts/api-call-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verdict.call_id", is("api-call-1")))
                .andExpect(jsonPath("$.forensics.turns.length()", is(2)));

        // Invalid call_id fails with 422 JSON {"detail": ...}
        String badCall = """
                {
                  "call_id": "bad call !!",
                  "agent_id": "api-ag-1",
                  "started_at": "2026-12-05T11:30:00+05:30",
                  "utterances": []
                }
                """;
        mockMvc.perform(post("/v1/audit").contentType(MediaType.APPLICATION_JSON).content(badCall))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail").isString());

        // Strict halt streaming session lifecycle
        String openReq = """
                {
                  "call_id": "sess-1",
                  "agent_id": "api-ag-2",
                  "call_type": "collections",
                  "product": "personal_loan",
                  "started_at": "2026-12-05T12:00:00+05:30",
                  "strict_halt": true
                }
                """;
        mockMvc.perform(post("/v1/sessions").contentType(MediaType.APPLICATION_JSON).content(openReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.call_id", is("sess-1")));

        String breachTurn = """
                {"idx": 0, "speaker": "agent", "text": "You will be arrested today!", "t_offset_ms": 0}
                """;
        mockMvc.perform(post("/v1/sessions/sess-1/utterances").contentType(MediaType.APPLICATION_JSON).content(breachTurn))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.halted", is(true)));

        String postHaltTurn = """
                {"idx": 1, "speaker": "customer", "text": "Please help", "t_offset_ms": 1000}
                """;
        mockMvc.perform(post("/v1/sessions/sess-1/utterances").contentType(MediaType.APPLICATION_JSON).content(postHaltTurn))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/v1/sessions/sess-1/close"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.action", is(3)));

        // Ledger verify + proof + tamper drill + checkpoint + inspect + presets + policy
        mockMvc.perform(get("/v1/ledger/verify"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok", is(true)))
                .andExpect(jsonPath("$.length", greaterThanOrEqualTo(2)));

        mockMvc.perform(get("/v1/ledger/proof/0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified", is(true)));

        mockMvc.perform(post("/v1/ledger/tamper-drill").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.detected", is(true)));

        mockMvc.perform(post("/v1/ledger/checkpoint"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hmac_sha256").isString());

        mockMvc.perform(get("/v1/presets"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()", is(10)));

        mockMvc.perform(get("/v1/policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version", is("2026.12-r1")));

        String inspectReq = """
                {"text": "Read out your OTP right now", "speaker": "agent", "product": "support", "call_type": "support"}
                """;
        mockMvc.perform(post("/v1/inspect/utterance").contentType(MediaType.APPLICATION_JSON).content(inspectReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.combined_action", is("HALT")));

        mockMvc.perform(post("/v1/simulate?n=15&violation_rate=0.4&seed=99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.audited", is(15)));

        mockMvc.perform(get("/v1/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metrics.calls", greaterThanOrEqualTo(15)));

        mockMvc.perform(post("/v1/audit/parity").contentType(MediaType.APPLICATION_JSON).content(breachCall))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equal", is(true)));

        mockMvc.perform(get("/v1/breakers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.total_agents", greaterThanOrEqualTo(1)));

        var bench = mockMvc.perform(get("/v1/benchmark/report"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.running").isBoolean());
        // A fresh checkout may have no report yet; when one is on disk it must be served.
        if (java.nio.file.Files.isRegularFile(java.nio.file.Path.of("reports/benchmark_report.json"))) {
            bench.andExpect(jsonPath("$.report").isMap())
                    .andExpect(jsonPath("$.report_source", org.hamcrest.Matchers.anyOf(is("disk"), is("live"))));
        }
    }
}
