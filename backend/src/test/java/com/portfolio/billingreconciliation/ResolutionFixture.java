package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.events.*;
import com.portfolio.billingreconciliation.service.ReconciliationService;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

abstract class ResolutionFixture extends ApiAuthFixture {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ReconciliationService worker;
    @Autowired JdbcTemplate db;
    @Autowired OutboxRepository outbox;
    BrowserSession analyst;
    BrowserSession manager;

    @BeforeEach
    void signIn() throws Exception {
        analyst = login(mvc, "analyst");
        manager = login(mvc, "ops-lead");
    }

    CorrectionEvent executeRefundCorrection() throws Exception {
        String base = caseUrl(scenario("DUPLICATE_REFUND"));
        var sim = call(analyst, post(base + "/resolution-simulation"), 200);
        var request = submit(analyst, base, sim, UUID.randomUUID().toString(), 201);
        decision(manager, resolutionUrl(request), "approve", 200);
        call(manager, post(resolutionUrl(request) + "/execute"), 200);
        try (var scope = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
            UUID id = db.queryForObject("select event_id from correction_outbox where aggregate_id=?", UUID.class,
                    UUID.fromString(request.get("id").asText()));
            return outbox.findById(id).orElseThrow().event();
        }
    }

    JsonNode scenario(String name) throws Exception {
        var execution = call(analyst, body(post("/api/scenarios/executions").header("Idempotency-Key",UUID.randomUUID()),
                Map.of("scenario",name,"seed",42)),202);
        try (var ignored = WorkspaceContext.open(WorkspaceContext.TRAINING)) { worker.processPendingRun(); }
        return call(analyst, get("/api/cases").param("scenarioId",execution.get("id").asText()),200).get("items").get(0);
    }

    JsonNode submit(BrowserSession session, String base, JsonNode sim, String key, int status) throws Exception {
        return call(session, body(post(base + "/resolutions").header("Idempotency-Key", key),
                Map.of("version", sim.path("version").asText())),status);
    }

    void decision(BrowserSession session, String url, String action, int status) throws Exception {
        call(session, body(post(url + "/" + action), Map.of("reason","Reviewed synthetic evidence.")),status);
    }

    JsonNode call(BrowserSession session, MockHttpServletRequestBuilder request, int status) throws Exception {
        var response = mvc.perform(session.request(request)).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        return json.readTree(response.getContentAsByteArray());
    }

    MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder builder, Object value) throws Exception {
        return builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(value));
    }

    static String resolutionUrl(JsonNode req) { return "/api/resolutions/" + req.get("id").asText(); }
    static String caseUrl(JsonNode item) { return "/api/cases/" + item.get("id").asText(); }
}
