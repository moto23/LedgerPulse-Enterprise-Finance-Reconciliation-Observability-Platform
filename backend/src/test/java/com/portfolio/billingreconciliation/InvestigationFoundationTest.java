package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.portfolio.billingreconciliation.investigation.InvestigationResponse;
import com.portfolio.billingreconciliation.investigation.InvestigationResponse.*;
import com.portfolio.billingreconciliation.security.InvestigationTools;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(properties={"app.security.private-training=true", "app.security.demo-capacity=8"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext
class InvestigationFoundationTest extends ResolutionFixture {
    @Autowired InvestigationTools tools;

    @Test
    void labeledScenariosProduceDeterministicPacketsAndValidateOfflineResponses() throws Exception {
        try (var reader = new BufferedReader(new InputStreamReader(getClass().getResourceAsStream(
                "/investigation/evaluation-v1.jsonl"), StandardCharsets.UTF_8))) {
            for (String line : reader.lines().toList()) checkFixture(json.readTree(line));
        }
    }

    private void checkFixture(JsonNode fixture) throws Exception {
        var execution = call(analyst, body(post("/api/scenarios/executions").header("Idempotency-Key", UUID.randomUUID()),
                java.util.Map.of("scenario",fixture.get("scenario").asText(), "seed", fixture.get("seed").asLong())), 202);
        try (var scope = WorkspaceContext.open(WorkspaceContext.TRAINING)) { worker.processPendingRun(); }
        var item = call(analyst, get("/api/cases").param("scenarioId", execution.get("id").asText()), 200)
                .get("items").get(0);
        var url = caseUrl(item) + "/evidence-packet";
        var envelope = call(analyst, get(url), 200);
        assertThat(call(analyst, get(url), 200)).isEqualTo(envelope);
        var packet = envelope.get("packet");
        assertThat(packet.at("/investigation/classification").asText()).isEqualTo(fixture.get("expectedClassification").asText());
        var types = packet.get("observations").findValuesAsText("type");
        fixture.get("requiredTypes").fields().forEachRemaining(entry ->
                assertThat(types.stream().filter(entry.getKey()::equals).count()).isEqualTo(entry.getValue().asInt()));
        assertThat(packet.at("/resolution/availableActions")).isEqualTo(fixture.get("expectedActions"));
        UUID id = UUID.fromString(item.get("id").asText());
        assertThatThrownBy(() -> tools.getTransactionHistory(id)).isInstanceOf(AccessDeniedException.class);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                "analyst", null, AuthorityUtils.createAuthorityList("ROLE_ANALYST")));
        try {
            var versioned = tools.getCaseEvidence(id);
            var row = versioned.packet().observations().stream()
                    .filter(observation -> observation.type().equals(fixture.get("citationType").asText()))
                    .findFirst().orElseThrow();
            var action = tools.getAvailableResolutionActions(id).stream()
                    .map(code -> new Recommendation(code, List.of(row.id()))).toList();
            var hypothesis = new Finding(fixture.get("hypothesis").asText(), List.of(row.id()));
            var fact = new ObservedFact(row.id(), FactField.TYPE, row.type());
            var valid = response(hypothesis, fact, action);
            String version = versioned.packetVersion();
            assertThat(tools.validate(id, version, valid).verifiedFactCount()).isOne();
            assertThat(tools.validate(id, version, valid).accepted()).isTrue();
            assertThat(tools.validate(id, "another-packet", valid).accepted()).isFalse();
            assertThat(tools.validate(id, version, response(new Finding("Unverified", List.of("PAYMENT:-1")), fact, action))
                    .errors()).contains("INVALID_FINDING_OR_CITATION");
            assertThat(tools.validate(id, version, response(hypothesis, new ObservedFact(row.id(), FactField.AMOUNT, "99999"), action))
                    .errors()).contains("UNSUPPORTED_OBSERVED_FACT");
            assertThat(tools.validate(id, version, response(hypothesis, fact,
                    List.of(new Recommendation("EXECUTE", List.of(row.id()))))).accepted()).isFalse();
            assertThat(tools.getEventTimeline(id)).isNotEmpty();
            assertThat(tools.simulateResolution(id).availableActions()).isEqualTo(tools.getAvailableResolutionActions(id));
            try (var scope = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
                assertThat(db.queryForObject("select count(*) from resolution_requests where case_id=?", Integer.class, id)).isZero();
            }
        } finally { SecurityContextHolder.clearContext(); }
    }

    @Test
    void defaultModeKeepsTheFinancialAndEvidenceWorkflowAvailable() throws Exception {
        String path = caseUrl(scenario("DUPLICATE_REFUND"));
        assertThat(call(analyst, post(path + "/ai-investigation"), 503).path("message").asText()).isEqualTo("AI_DISABLED");
        assertThat(call(analyst, get(path + "/evidence-packet"), 200).path("packetVersion").asText()).isNotBlank();
    }

    @Test
    void foreignAndAnonymousSessionsCannotReadPacket() throws Exception {
        var item = scenario("DUPLICATE_PAYMENT");
        String url = caseUrl(item) + "/evidence-packet";
        var anonymous = csrf(mvc, new MockHttpSession());
        call(anonymous, get(url), 401);
        call(anonymous, post("/api/auth/demo"), 201);
        call(csrf(mvc, anonymous.session()), get(url), 404);
    }

    @Test
    void incompleteSnapshotAndLedgerReplacementRemainExplicit() throws Exception {
        var item = scenario("DUPLICATE_REFUND");
        String url = caseUrl(item) + "/evidence-packet";
        var original = call(analyst, get(url), 200).get("packet");
        String csv = "order_id,customer_id,order_created_at,amount,currency,expected_settlement_date\n"
                + "OTHER,C,2025-01-01T10:00:00Z,12.00,USD,2025-01-03\n";
        call(analyst, multipart("/api/imports/orders").file(new MockMultipartFile("file", "orders.csv",
                "text/csv", csv.getBytes(StandardCharsets.UTF_8))), 200);
        var updated = call(analyst, get(url), 200).get("packet");
        assertThat(updated.get("observations")).isEqualTo(original.get("observations"));
        assertThat(updated.get("historicalReplayState")).isEqualTo(original.get("historicalReplayState"));
        assertThat(updated.at("/resolution/availableActions")).isEmpty();
        assertThat(updated.at("/resolution/currentStateCheckedBySimulator").isNull()).isTrue();

        try (var scope = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
            db.update("update investigation_cases set evidence='[]' where id=?", UUID.fromString(item.get("id").asText()));
        }
        var missing = call(analyst, get(url), 200).get("packet");
        assertThat(missing.get("observations").findValuesAsText("type")).containsExactly("EXCEPTION");
        assertThat(missing.get("limitations").toString()).contains("No transaction observations");
    }

    private static InvestigationResponse response(Finding finding, ObservedFact fact, List<Recommendation> actions) {
        return new InvestigationResponse("Review the captured discrepancy.", finding, List.of(finding), List.of(fact),
                List.of(), actions, List.of("Cause needs confirmation."), List.of(), List.of("Inspect source records."));
    }
}
