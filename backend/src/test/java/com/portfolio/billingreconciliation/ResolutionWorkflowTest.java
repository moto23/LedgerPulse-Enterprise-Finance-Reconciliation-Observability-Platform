package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;

import com.portfolio.billingreconciliation.service.AuditService;

import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import org.junit.jupiter.api.Test;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;


import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;



@SpringBootTest(properties = {"app.security.private-training=true", "app.security.demo-capacity=8"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ResolutionWorkflowTest extends ResolutionFixture {
    @SpyBean AuditService audit;

    @Test
    void captureReversalRequiresReviewAndConcurrentExecutionPostsExactlyOnce() throws Exception {
        var item = scenario("DUPLICATE_PAYMENT");
        String base = caseUrl(item);
        var evidence = call(analyst, get(base + "/evidence"), 200);
        var sim = call(analyst, post(base + "/resolution-simulation"), 200);
        assertThat(sim).isEqualTo(call(analyst, post(base + "/resolution-simulation"), 200));
        assertThat(sim.path("supported").asBoolean()).as(sim.toString()).isTrue();
        var order = sim.at("/before/ordered").decimalValue();
        assertMoney(sim, "/before/paid", order.add(order));
        assertMoney(sim, "/after/paid", order);
        assertMoney(sim, "/after/settled", order);
        assertMoney(sim, "/discrepancy/currentAmount", order);
        assertMoney(sim, "/discrepancy/projectedAmount", BigDecimal.ZERO);
        assertMoney(sim, "/discrepancy/absoluteReduction", order);
        assertMoney(sim, "/discrepancy/percentageReduction", new BigDecimal("100"));
        assertMoney(sim, "/postings/0/amount", order.negate());
        assertMoney(sim, "/postings/1/amount", order.negate());
        assertThat(sim.at("/after/classification").asText()).isEqualTo("MATCHED");
        String key = UUID.randomUUID().toString();
        var req = submit(analyst, base, sim, key, 201);
        assertThat(req.at("/proposal/discrepancy")).isEqualTo(sim.path("discrepancy"));
        assertThat(submit(analyst, base, sim, key, 201)).isEqualTo(req);
        String url = resolutionUrl(req);
        call(manager, post(url + "/execute"), 409);
        call(analyst, post(url + "/execute"), 403);
        decision(analyst, url, "approve", 403);
        decision(manager, url, "approve", 200);
        assertThat(postings(req)).isZero();
        BrowserSession second = login(mvc, "ops-lead");
        try (var pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            Callable<JsonNode> firstCall = () -> executeTogether(ready, manager, url);
            Callable<JsonNode> secondCall = () -> executeTogether(ready, second, url);
            var f1 = pool.submit(firstCall);
            var f2 = pool.submit(secondCall);
            assertThat(f1.get(20, TimeUnit.SECONDS)).isEqualTo(f2.get(20, TimeUnit.SECONDS));
        }
        var done = call(manager, post(url + "/execute"), 200);
        assertThat(done.get("history").findValuesAsText("status")).containsExactly("SUBMITTED","APPROVED","EXECUTED");
        assertThat(done.get("history").findValuesAsText("actor")).containsExactly("analyst","ops-lead","ops-lead");
        assertThat(postings(req)).isEqualTo(2);
        assertThat(pendingEvents(req)).isOne();
        assertThat(call(analyst, get(base + "/evidence"), 200)).isEqualTo(evidence);
        var verified = call(analyst, get(base), 200);
        assertThat(verified.path("verifiedResolutionId")).isEqualTo(req.get("id"));
        assertThat(verified.path("status").asText()).isEqualTo("RESOLVED");
        var run = call(analyst, post("/api/reconciliation-runs"), 200);
        try (var ignored = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
            worker.processPendingRun();
            assertThat(db.queryForObject("select status from reconciliation_results where run_id=? and order_id=?",
                    String.class, run.get("id").asLong(), evidence.get(0).get("identifier").asText())).isEqualTo("MATCHED");
        }
    }

    @Test
    void refundReversalRollsBackIfTerminalAuditFailsAndCanBeRetried() throws Exception {
        var item = scenario("DUPLICATE_REFUND");
        var base = caseUrl(item);
        var evidence = call(analyst, get(base + "/evidence"), 200);
        var sim = call(analyst, post(base + "/resolution-simulation"), 200);
        assertThat(sim.path("supported").asBoolean()).as(sim.toString()).isTrue();
        BigDecimal order = sim.at("/before/ordered").decimalValue();
        assertMoney(sim, "/before/refunded", order.add(order));
        assertMoney(sim, "/before/netCaptured", order.negate());
        assertMoney(sim, "/after/refunded", order);
        assertMoney(sim, "/after/netCaptured", BigDecimal.ZERO);
        assertMoney(sim, "/discrepancy/currentAmount", order);
        assertMoney(sim, "/discrepancy/projectedAmount", BigDecimal.ZERO);
        assertThat(sim.at("/discrepancy/basis").asText()).isEqualTo("REFUNDED_ABOVE_CAPTURED");
        assertMoney(sim, "/after/settled", order);
        var req = submit(analyst, base, sim, UUID.randomUUID().toString(), 201);
        String url = resolutionUrl(req);
        decision(manager, url, "approve", 200);
        doThrow(new IllegalStateException("Injected audit failure")).doCallRealMethod().when(audit)
                .record(eq("RESOLUTION_EXECUTED"), eq("RESOLUTION_REQUEST"), eq(req.get("id").asText()), anyString());
        call(manager, post(url + "/execute"), 500);
        assertThat(postings(req)).isZero();
        assertThat(pendingEvents(req)).isZero();
        var pending = call(manager, get(url), 200);
        assertThat(pending.path("status").asText()).isEqualTo("APPROVED");
        assertThat(pending.get("history")).hasSize(2);
        assertThat(call(analyst, post(base + "/resolution-simulation"), 200)).isEqualTo(sim);
        assertThat(call(manager, post(url + "/execute"), 200).path("status").asText()).isEqualTo("EXECUTED");
        assertThat(postings(req)).isOne();
        assertThat(pendingEvents(req)).isOne();
        assertThat(call(analyst, get(base + "/evidence"), 200)).isEqualTo(evidence);
    }

    @Test
    void staleApprovalRejectionCancellationAndRoleSeparation() throws Exception {
        var item = scenario("DUPLICATE_REFUND");
        var base = caseUrl(item);
        var sim = call(analyst, post(base + "/resolution-simulation"), 200);
        var own = submit(manager, base, sim, UUID.randomUUID().toString(), 201);
        decision(manager, resolutionUrl(own), "approve", 403);
        decision(analyst, resolutionUrl(own), "cancel", 403);
        decision(manager, resolutionUrl(own), "cancel", 200);
        var rejected = submit(analyst, base, sim, UUID.randomUUID().toString(), 201);
        decision(manager, resolutionUrl(rejected), "reject", 200);
        call(manager, post(resolutionUrl(rejected) + "/execute"), 409);
        var req = submit(analyst, base, sim, UUID.randomUUID().toString(), 201);
        var url = resolutionUrl(req);
        decision(manager, url, "approve", 200);
        scenario("MISSING_SETTLEMENT"); // Committed workspace ledger revision changes.
        call(manager, post(url + "/execute"), 409);
        assertThat(postings(req)).isZero();
        decision(analyst, url, "cancel", 200);
        assertThat(call(analyst, get(base + "/resolutions"), 200)).hasSize(3);
        var anonymous = csrf(mvc, new MockHttpSession());
        call(anonymous, post(url + "/execute"), 401);
        call(anonymous, post("/api/auth/demo"), 201);
        var foreign = csrf(mvc, anonymous.session());
        call(foreign, get(url), 404);
        call(foreign, get(base + "/resolutions"), 404);
        call(foreign, post(base + "/resolution-simulation"), 404);
        submit(foreign, base, sim, UUID.randomUUID().toString(), 404);
    }

    @Test
    void overdueSettlementStaysOpenAndWaiverHasNoVerifiedOutcome() throws Exception {
        var item = scenario("MISSING_SETTLEMENT");
        var base = caseUrl(item);
        var sim = call(analyst, post(base + "/resolution-simulation"), 200);
        assertThat(sim.path("supported").asBoolean()).isFalse();
        assertThat(sim.at("/before/classification").asText()).isEqualTo("SETTLEMENT_DELAYED");
        assertThat(sim.at("/discrepancy/status").asText()).isEqualTo("NOT_APPLICABLE");
        assertThat(sim.at("/discrepancy/projectedAmount").isNull()).isTrue();
        assertThat(call(analyst, get(base + "/resolution-actions"), 200).get("actions")).isEmpty();
        String url = "/api/dashboard/exceptions/" + item.get("sourceResultId").asLong();
        call(manager, body(patch(url), Map.of("operationalStatus","RESOLVED","resolutionReason","reviewed")), 409);
        call(manager, body(patch(url), Map.of("operationalStatus","WAIVED","resolutionReason","accepted delay")), 200);
        var waived = call(analyst, get(base), 200);
        assertThat(waived.path("status").asText()).isEqualTo("WAIVED");
        assertThat(waived.path("verifiedResolutionId").isNull()).isTrue();
        call(analyst, body(post(base + "/resolutions").header("Idempotency-Key","unsupported"),
                Map.of("version","0".repeat(64))),409);
    }

    @Test
    void replacingTheOrderWithAnIdenticalBusinessRecordInvalidatesTheApproval() throws Exception {
        var item = scenario("DUPLICATE_PAYMENT");
        String base = caseUrl(item);
        var evidence = call(analyst, get(base + "/evidence"), 200);
        var sim = call(analyst, post(base + "/resolution-simulation"), 200);
        var key = UUID.randomUUID().toString();
        var req = submit(analyst, base, sim, key, 201);
        call(analyst, body(post(base + "/resolutions").header("Idempotency-Key", key),
                Map.of("version", "f".repeat(64))), 409);
        decision(manager, resolutionUrl(req), "approve", 200);
        var order = evidence.get(0);
        var csv = "order_id,customer_id,order_created_at,amount,currency,expected_settlement_date\n"
                + String.join(",", order.get("identifier").asText(), "C", "2025-01-01T10:00:00Z",
                        order.get("amount").asText(), "USD", "2025-01-03") + "\n";
        var file = new org.springframework.mock.web.MockMultipartFile("file", "orders.csv", "text/csv",
                csv.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        call(analyst, multipart("/api/imports/orders").file(file), 200);
        call(manager, post(resolutionUrl(req) + "/execute"), 409);
        assertThat(postings(req)).isZero();
        assertThat(call(analyst, post(base + "/resolution-simulation"), 200).path("supported").asBoolean()).isFalse();
        assertThat(call(analyst, get(base + "/evidence"), 200)).isEqualTo(evidence);
    }

    @Test
    void duplicateClassificationAloneCannotAuthorizeAnUnlinkedSettlementReversal() throws Exception {
        var execution = call(analyst, body(post("/api/scenarios/executions").header("Idempotency-Key", UUID.randomUUID()),
                Map.of("scenario", "DUPLICATE_PAYMENT", "seed", 42)), 202);
        String id = execution.get("id").asText();
        String prefix = com.portfolio.billingreconciliation.domain.ScenarioExecutionEntity.prefix(UUID.fromString(id));
        try (var ignored = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
            db.update("update provider_settlements set payment_id=? where settlement_id=?", prefix + "P1", prefix + "S2");
            worker.processPendingRun();
        }
        var item = call(analyst, get("/api/cases").param("scenarioId", id), 200).get("items").get(0);
        var sim = call(analyst, post(caseUrl(item) + "/resolution-simulation"), 200);
        assertThat(sim.at("/before/classification").asText()).isEqualTo("DUPLICATE_PAYMENT");
        assertThat(sim.path("supported").asBoolean()).isFalse();
        assertThat(sim.get("postings")).isEmpty();
    }

    private JsonNode executeTogether(CountDownLatch ready, BrowserSession session, String url) throws Exception {
        ready.countDown();
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        return call(session, post(url + "/execute"), 200);
    }

    private int postings(JsonNode req) {
        try (var ignored = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
            return db.queryForObject("select count(*) from resolution_reversals where request_id=?", Integer.class,
                    UUID.fromString(req.get("id").asText()));
        }
    }

    private int pendingEvents(JsonNode req) {
        try (var scope = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
            return db.queryForObject("select count(*) from correction_outbox where aggregate_id=? and status='PENDING'",
                    Integer.class, UUID.fromString(req.get("id").asText()));
        }
    }

    private static void assertMoney(JsonNode sim, String path, BigDecimal expected) {
        assertThat(sim.at(path).decimalValue()).isEqualByComparingTo(expected);
    }


}
