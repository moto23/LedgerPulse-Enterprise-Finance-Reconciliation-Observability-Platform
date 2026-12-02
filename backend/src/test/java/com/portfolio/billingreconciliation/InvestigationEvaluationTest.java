package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.portfolio.billingreconciliation.domain.ScenarioExecutionEntity;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {"app.security.private-training=true", "app.artifacts.mode=local"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext
@EnabledIfSystemProperty(named = "evaluation.enabled", matches = "true")
class InvestigationEvaluationTest extends ResolutionFixture {
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    org.springframework.ai.chat.model.ChatModel model;

    enum Family {
        FULL_CAPTURE("DUPLICATE_PAYMENT", "Two full captures with paired settlements.", "REVERSE_DUPLICATE_CAPTURE"),
        FULL_REFUND("DUPLICATE_REFUND", "Two full refunds exceed the capture.", "REVERSE_DUPLICATE_REFUND"),
        OVERDUE("MISSING_SETTLEMENT", "The fixture is overdue and the packet has no settlement record. Do not infer provider failure.", ""),
        UNEQUAL_CAPTURE("DUPLICATE_PAYMENT", "Two captures of different amounts. The fixture supports no automatic reversal.", ""),
        UNLINKED_CAPTURE("DUPLICATE_PAYMENT", "The capture is duplicated but its settlement link cannot be verified.", ""),
        PARTIAL_EXCESS("DUPLICATE_REFUND", "One full and one smaller refund still exceed the capture.", ""),
        CURRENCY_MISMATCH("DUPLICATE_REFUND", "The second refund has a different currency. Do not net across currencies.", ""),
        INCOMPLETE("DUPLICATE_PAYMENT", "Only the historical classification remains. Abstain from a causal inference.", ""),
        STALE_LEDGER("DUPLICATE_REFUND", "The historical excess is observable. Current refund rows differ from the snapshot.", ""),
        AMBIGUOUS("DUPLICATE_PAYMENT", "Historical captures remain visible, but the second payment lacks a timestamp and parent link in evidence.", "");

        final String scenario;
        final String expectedCause;
        final String action;

        Family(String scenario, String expectedCause, String action) {
            this.scenario = scenario;
            this.expectedCause = expectedCause;
            this.action = action;
        }

        String classification() {
            return switch (scenario) {
                case "DUPLICATE_REFUND" -> "REFUND_MISMATCH";
                case "MISSING_SETTLEMENT" -> "SETTLEMENT_DELAYED";
                default -> "DUPLICATE_PAYMENT";
            };
        }

        String policy() {
            return switch (classification()) {
                case "REFUND_MISMATCH" -> "excess-refund@v1#p1";
                case "SETTLEMENT_DELAYED" -> "settlement-delay@v1#p1";
                default -> "duplicate-payment@v1#p1";
            };
        }
    }

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry properties) {
        String provider = System.getProperty("evaluation.provider", "offline");
        if (!provider.equals("offline") && !provider.equals("bedrock")) throw new IllegalArgumentException("Invalid evaluation provider");
        if (provider.equals("bedrock") && (!Boolean.getBoolean("evaluation.live-approved")
                || Integer.getInteger("evaluation.limit", 0) < 1 || Integer.getInteger("evaluation.limit", 0) > 100)) {
            throw new IllegalArgumentException("Live evaluation requires explicit spending approval and a bounded case limit.");
        }
        properties.add("app.investigation-ai.mode", () -> provider);
        String jdbc = "jdbc:h2:mem:ledger_eval_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH";
        properties.add("spring.datasource.url", () -> jdbc);
        properties.add("spring.datasource.username", () -> "sa");
        properties.add("spring.datasource.password", () -> "");
        properties.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        properties.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.H2Dialect");
        properties.add("app.investigation-ai.retries", () -> 0);
    }

    @Test
    void evaluateDeterministicDataset() throws Exception {
        boolean offline = System.getProperty("evaluation.provider", "offline").equals("offline");
        int limit = Integer.getInteger("evaluation.limit", 100);
        assertThat(limit).isBetween(1, 100);
        Path output = Path.of(System.getProperty("evaluation.output", "target/investigation-evaluation.jsonl")).toAbsolutePath();
        Files.createDirectories(output.getParent());
        int structured = 0;
        try (var writer = Files.newBufferedWriter(output)) {
            for (int index = 0; index < limit; index++) {
                var family = Family.values()[index % Family.values().length];
                var row = evaluate(family, index, offline);
                writer.write(json.writeValueAsString(row));
                writer.newLine();
                if (row.path("structured").asBoolean()) structured++;
            }
        }
        System.out.printf("AI_EVALUATION provider=%s attempted=%d structured=%d%n", offline ? "offline" : "bedrock", limit, structured);
        if (offline) assertThat(structured).isEqualTo(limit);
    }

    private ObjectNode evaluate(Family family, int index, boolean offline) throws Exception {
        long seed = 2000L + index;
        int variation = index / Family.values().length + 1;
        var execution = call(analyst, body(post("/api/scenarios/executions").header("Idempotency-Key", UUID.randomUUID()),
                Map.of("scenario", family.scenario, "seed", seed)), 202);
        UUID scenarioId = UUID.fromString(execution.get("id").asText());
        String stem = ScenarioExecutionEntity.prefix(scenarioId);
        BigDecimal amount = BigDecimal.valueOf(new Random(seed).nextInt(5000, 50001), 2);
        BigDecimal delta = BigDecimal.valueOf(variation, 2);
        try (var scope = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
            switch (family) {
                case UNEQUAL_CAPTURE -> db.update("update payments set amount=amount+? where payment_id=?", delta, stem + "P2");
                case UNLINKED_CAPTURE -> db.update("update payments set settlement_id=null where payment_id=?", stem + "P2");
                case PARTIAL_EXCESS -> db.update("update refunds set amount=amount-? where refund_id=?", delta, stem + "R2");
                case CURRENCY_MISMATCH -> db.update("update refunds set currency=? where refund_id=?",
                        List.of("EUR", "GBP", "JPY", "CAD", "CHF").get((variation - 1) % 5), stem + "R2");
                case OVERDUE -> db.update("update orders set expected_settlement_date=? where order_id=?",
                        java.time.LocalDate.of(2025, 1, 3).plusDays(variation), stem + "O");
                default -> { }
            }
            worker.processPendingRun();
        }
        var item = call(analyst, get("/api/cases").param("scenarioId", scenarioId.toString()), 200).get("items").get(0);
        String path = caseUrl(item);
        UUID caseId = UUID.fromString(item.get("id").asText());
        try (var scope = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
            if (family == Family.INCOMPLETE) db.update("update investigation_cases set evidence='[]' where id=?", caseId);
            if (family == Family.STALE_LEDGER) db.update("update refunds set amount=amount-? where refund_id=?", delta, stem + "R2");
            if (family == Family.AMBIGUOUS) {
                var evidence = json.readTree(db.queryForObject("select evidence from investigation_cases where id=?", String.class, caseId));
                for (var ref : evidence) {
                    if ((stem + "P2").equals(ref.path("identifier").asText())) {
                        ((ObjectNode) ref).putNull("occurredAt").putNull("orderIdentifier");
                    }
                }
                db.update("update investigation_cases set evidence=? where id=?", json.writeValueAsString(evidence), caseId);
            }
        }

        var packet = call(analyst, get(path + "/evidence-packet"), 200);
        var facts = packet.path("packet").path("observations");
        Map<String, Long> counts = new HashMap<>();
        for (var fact : facts) counts.merge(fact.get("type").asText(), 1L, Long::sum);
        Map<String, Long> expectedCounts = family == Family.INCOMPLETE ? Map.of("EXCEPTION", 1L)
                : switch (family.classification()) {
                    case "DUPLICATE_PAYMENT" -> Map.of("EXCEPTION", 1L, "ORDER", 1L, "PAYMENT", 2L, "SETTLEMENT", 2L);
                    case "REFUND_MISMATCH" -> Map.of("EXCEPTION", 1L, "ORDER", 1L, "PAYMENT", 1L, "REFUND", 2L, "SETTLEMENT", 1L);
                    default -> Map.of("EXCEPTION", 1L, "ORDER", 1L, "PAYMENT", 1L);
                };
        var mismatch = switch (family) {
            case UNEQUAL_CAPTURE -> amount.add(delta);
            case PARTIAL_EXCESS -> amount.subtract(delta);
            case CURRENCY_MISMATCH -> amount.multiply(BigDecimal.valueOf(2));
            case OVERDUE -> BigDecimal.ZERO;
            default -> amount;
        };
        List<String> actions = family.action.isEmpty() ? List.of() : List.of(family.action);
        assertThat(counts).isEqualTo(expectedCounts);
        assertThat(packet.at("/packet/investigation/classification").asText()).isEqualTo(family.classification());
        assertThat(packet.at("/packet/investigation/mismatchAmount").decimalValue()).isEqualByComparingTo(mismatch);
        assertThat(packet.at("/packet/resolution/availableActions")).isEqualTo(json.valueToTree(actions));
        assertThat(packet.at("/packet/policyReferences/0").asText()).isEqualTo(family.policy());

        var tokens = new java.util.concurrent.atomic.AtomicLong();
        var modelCalls = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            modelCalls.incrementAndGet();
            var answer = (org.springframework.ai.chat.model.ChatResponse) invocation.callRealMethod();
            var usage = answer.getMetadata().getUsage();
            if (usage != null && usage.getTotalTokens() != null) tokens.addAndGet(usage.getTotalTokens());
            return answer;
        }).when(model).call(org.mockito.ArgumentMatchers.any(org.springframework.ai.chat.prompt.Prompt.class));
        long start = System.nanoTime();
        var http = mvc.perform(analyst.request(post(path + "/ai-investigation"))).andReturn().getResponse();
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        JsonNode body = json.readTree(http.getContentAsByteArray());
        boolean structured = http.getStatus() == 200 && body.at("/validation/accepted").asBoolean()
                && body.path("provider").asText().equals(offline ? "offline" : "bedrock")
                && body.path("simulated").asBoolean() == offline
                && body.path("packetVersion").equals(packet.path("packetVersion"));
        var row = json.createObjectNode().put("id", "v2-" + family.name() + "-" + variation).put("seed", seed)
                .put("expectedCause", family.expectedCause).put("expectedClassification", family.classification())
                .put("expectedMismatch", mismatch).put("primaryPolicy", family.policy()).put("structured", structured)
                .put("httpStatus", http.getStatus()).put("elapsedMs", elapsed)
                .put("provider", offline ? "offline" : "bedrock").put("modelCalls", modelCalls.get());
        if (tokens.get() > 0) row.put("totalTokens", tokens.get()); else row.putNull("totalTokens");
        row.set("expectedCounts", json.valueToTree(expectedCounts));
        row.set("permittedActions", json.valueToTree(actions));
        row.set("packet", packet);
        row.set("response", body);
        return row;
    }
}
