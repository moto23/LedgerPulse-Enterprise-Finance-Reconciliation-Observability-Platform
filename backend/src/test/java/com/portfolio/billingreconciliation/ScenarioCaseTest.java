package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.service.ReconciliationService;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = "app.security.demo-capacity=8")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ScenarioCaseTest extends ApiAuthFixture {
    private static final String EXECUTIONS = "/api/scenarios/executions";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private ReconciliationService worker;

    @Test
    void seededScenariosYieldRealExceptionsAndPreserveExistingLedger() throws Exception {
        Demo demo = demo();
        uploadOrder(demo, "UNRELATED");
        mvc.perform(demo.browser().request(get("/api/scenarios"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));

        String first = start(demo, "DUPLICATE_PAYMENT", 42, "first");
        assertThat(start(demo, "DUPLICATE_PAYMENT", 42, "first")).isEqualTo(first);
        mvc.perform(scenarioRequest(demo, "DUPLICATE_PAYMENT", 43, "first")).andExpect(status().isConflict());
        mvc.perform(scenarioRequest(demo, "MISSING_SETTLEMENT", 42, "while-active")).andExpect(status().isConflict());
        mvc.perform(demo.browser().request(get(EXECUTIONS + "/" + first)))
                .andExpect(jsonPath("$.status").value("STARTED"));
        mvc.perform(demo.browser().request(get("/api/cases"))).andExpect(jsonPath("$.totalElements").value(0));
        process(demo);
        String firstCase = expectCase(demo, first, "DUPLICATE_PAYMENT");
        JsonNode firstEvidence = evidence(demo, firstCase);
        assertThat(firstEvidence.findValuesAsText("kind"))
                .containsExactly("ORDER", "PAYMENT", "PAYMENT", "SETTLEMENT", "SETTLEMENT");
        var firstGraph = project(demo, firstCase, "graph");
        assertThat(firstGraph.get("edges").findValuesAsText("type"))
                .contains("ORDER_PAYMENT", "PAYMENT_SETTLEMENT", "EXCEPTION_EVIDENCE", "CASE_CONTEXT")
                .doesNotContain("PAYMENT_REFUND");
        assertThat(firstGraph.get("edges").findValuesAsText("type").stream()
                .filter("ORDER_PAYMENT"::equals).count()).isEqualTo(2);
        var firstTimeline = project(demo, firstCase, "timeline");
        assertThat(firstTimeline.get("items").findValuesAsText("provenance"))
                .contains("LEDGER_OBSERVATION", "RECORDED_AUDIT", "DERIVED");
        var settlements = StreamSupport.stream(firstTimeline.get("items").spliterator(), false)
                .filter(item -> item.get("type").asText().equals("SETTLEMENT_OBSERVED")).toList();
        assertThat(settlements).hasSize(2);
        assertThat(settlements.get(0).get("timestamp")).isEqualTo(settlements.get(1).get("timestamp"));
        assertThat(settlements.get(0).get("id").asText()).isLessThan(settlements.get(1).get("id").asText());
        var graphIds = firstGraph.get("nodes").findValuesAsText("id");
        firstTimeline.get("items").forEach(item -> item.get("evidenceIds")
                .forEach(evidenceId -> assertThat(graphIds).contains(evidenceId.asText())));
        assertThat(start(demo, "DUPLICATE_PAYMENT", 42, "first")).isEqualTo(first);

        String second = start(demo, "MISSING_SETTLEMENT", 42, "while-active");
        process(demo);
        String secondCase = expectCase(demo, second, "SETTLEMENT_DELAYED");
        JsonNode secondEvidence = evidence(demo, secondCase);
        assertThat(secondEvidence.findValuesAsText("kind")).containsExactly("ORDER", "PAYMENT");
        assertThat(project(demo, secondCase, "graph").get("edges").findValuesAsText("type"))
                .contains("ORDER_PAYMENT").doesNotContain("PAYMENT_SETTLEMENT");
        assertThat(finalState(project(demo, secondCase, "timeline")).get("settled").asText()).isEqualTo("0");
        assertThat(secondEvidence.get(0).get("amount")).isEqualTo(firstEvidence.get(0).get("amount"));
        assertThat(secondEvidence.get(0).get("identifier")).isNotEqualTo(firstEvidence.get(0).get("identifier"));

        String third = start(demo, "DUPLICATE_REFUND", 7, "third");
        process(demo);
        String thirdCase = expectCase(demo, third, "REFUND_MISMATCH");
        assertThat(evidence(demo, thirdCase).findValuesAsText("kind"))
                .containsExactly("ORDER", "PAYMENT", "REFUND", "REFUND", "SETTLEMENT");
        assertThat(project(demo, thirdCase, "graph").get("edges").findValuesAsText("type").stream()
                .filter("PAYMENT_REFUND"::equals).count()).isEqualTo(2);
        var refundState = finalState(project(demo, thirdCase, "timeline"));
        var paid = new BigDecimal(refundState.get("paid").asText());
        assertThat(new BigDecimal(refundState.get("refunded").asText())).isEqualByComparingTo(paid.add(paid));
        assertThat(new BigDecimal(refundState.get("netCaptured").asText())).isEqualByComparingTo(paid.negate());
        mvc.perform(demo.browser().request(get("/api/cases").param("severity", "HIGH").param("size", "1")))
                .andExpect(jsonPath("$.totalElements").value(2)).andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.items[0].id").value(thirdCase));
        mvc.perform(demo.browser().request(get("/api/cases").param("severity", "HIGH").param("size", "1").param("page", "1")))
                .andExpect(jsonPath("$.items[0].id").value(firstCase));

        for (int pass = 0; pass < 2; pass++) {
            mvc.perform(demo.browser().request(post("/api/reconciliation-runs"))).andExpect(status().isOk());
            process(demo);
            // Three existing findings and the unrelated order's genuine missing payment.
            mvc.perform(demo.browser().request(get("/api/cases"))).andExpect(jsonPath("$.totalElements").value(4));
        }
        mvc.perform(demo.browser().request(get("/api/dashboard/summary"))).andExpect(jsonPath("$.totalOrders").value(4));
        uploadOrder(demo, "REPLACEMENT");
        assertThat(evidence(demo, firstCase)).isEqualTo(firstEvidence);
        assertThat(project(demo, firstCase, "graph")).isEqualTo(firstGraph);
        assertThat(project(demo, firstCase, "timeline")).isEqualTo(firstTimeline);
    }

    @Test
    void caseAssignmentsNotesAndEvidenceAreWorkspaceScoped() throws Exception {
        Demo owner = demo();
        Demo other = demo();
        String execution = start(owner, "DUPLICATE_REFUND", 5, "shared-key");
        process(owner);
        String id = expectCase(owner, execution, "REFUND_MISMATCH");
        mvc.perform(scenarioRequest(other, "DUPLICATE_REFUND", 5, "shared-key")).andExpect(status().isAccepted());
        mvc.perform(other.browser().request(get(EXECUTIONS + "/" + execution))).andExpect(status().isNotFound());
        mvc.perform(other.browser().request(get("/api/cases").param("scenarioId", execution))).andExpect(status().isNotFound());
        for (String suffix : new String[]{"", "/evidence", "/notes", "/graph", "/timeline"}) {
            mvc.perform(other.browser().request(get("/api/cases/" + id + suffix))).andExpect(status().isNotFound());
        }
        mvc.perform(other.browser().request(patch("/api/cases/" + id)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Foreign edit\"}")).andExpect(status().isNotFound());
        mvc.perform(owner.browser().request(patch("/api/cases/" + id)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"assignee\":\"" + other.actor() + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(owner.browser().request(patch("/api/cases/" + id)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Refund review\",\"status\":\"INVESTIGATING\",\"assignee\":\"" + owner.actor() + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("INVESTIGATING"))
                .andExpect(jsonPath("$.assignee").value(owner.actor())).andExpect(jsonPath("$.title").value("Refund review"));
        mvc.perform(owner.browser().request(post("/api/cases/" + id + "/notes"))
                        .header("X-Operator-Id", other.actor()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Compared both refunds.\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.actor").value(owner.actor()));
        mvc.perform(owner.browser().request(get("/api/cases/" + id + "/notes").param("size", "1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].body").value("Compared both refunds."));
    }

    @Test
    void missingScenarioInputsFailDurablyAndNamedLedgerCannotRunScenarios() throws Exception {
        var manager = login(mvc, "ops-lead");
        mvc.perform(manager.request(post(EXECUTIONS)).header("Idempotency-Key", "private")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"scenario\":\"MISSING_SETTLEMENT\",\"seed\":7}"))
                .andExpect(status().isForbidden());
        Demo demo = demo();
        String execution = start(demo, "MISSING_SETTLEMENT", 7, "replace-before-work");
        uploadOrder(demo, "KEEP-REPLACEMENT");
        process(demo);
        mvc.perform(demo.browser().request(get(EXECUTIONS + "/" + execution)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.resultCount").value(0));
        mvc.perform(demo.browser().request(get("/api/cases")))
                .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(demo.browser().request(get("/api/dashboard/summary")))
                .andExpect(jsonPath("$.totalOrders").value(1));
        assertThat(start(demo, "MISSING_SETTLEMENT", 7, "replace-before-work")).isEqualTo(execution);
    }

    private String expectCase(Demo demo, String execution, String expectedType) throws Exception {
        mvc.perform(demo.browser().request(get(EXECUTIONS + "/" + execution)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.resultCount").value(1));
        return read(mvc.perform(demo.browser().request(get("/api/cases").param("scenarioId", execution)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].type").value(expectedType))
                .andExpect(jsonPath("$.items[0].createdBy").value(demo.actor())))
                .get("items").get(0).get("id").asText();
    }

    private JsonNode evidence(Demo demo, String id) throws Exception {
        return read(mvc.perform(demo.browser().request(get("/api/cases/" + id + "/evidence"))).andExpect(status().isOk()));
    }

    private JsonNode project(Demo demo, String id, String resource) throws Exception {
        return read(mvc.perform(demo.browser().request(get("/api/cases/" + id + "/" + resource)))
                .andExpect(status().isOk()));
    }

    private JsonNode finalState(JsonNode timeline) {
        var items = timeline.get("items");
        return items.get(items.size() - 1).get("stateAfter").get(0);
    }

    private Demo demo() throws Exception {
        var session = csrf(mvc, new MockHttpSession());
        var user = read(mvc.perform(session.request(post("/api/auth/demo"))).andExpect(status().isCreated()));
        return new Demo(csrf(mvc, session.session()), user.get("workspaceId").asText(), user.get("username").asText());
    }

    private String start(Demo demo, String type, long seed, String key) throws Exception {
        return read(mvc.perform(scenarioRequest(demo, type, seed, key)).andExpect(status().isAccepted())).get("id").asText();
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder scenarioRequest(
            Demo demo, String type, long seed, String key) {
        return demo.browser().request(post(EXECUTIONS)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"scenario\":\"%s\",\"seed\":%d}".formatted(type, seed));
    }

    private void process(Demo demo) {
        try (var ignored = WorkspaceContext.open(demo.schema())) {
            worker.processPendingRun();
        }
    }

    private void uploadOrder(Demo demo, String order) throws Exception {
        var csv = """
                order_id,customer_id,order_created_at,amount,currency,expected_settlement_date
                %s,CUSTOMER,2026-01-01T00:00:00Z,100.00,USD,2026-01-03
                """.formatted(order);
        var file = new MockMultipartFile("file", "orders.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        mvc.perform(demo.browser().request(multipart("/api/imports/orders").file(file)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private record Demo(BrowserSession browser, String schema, String actor) {}
}
