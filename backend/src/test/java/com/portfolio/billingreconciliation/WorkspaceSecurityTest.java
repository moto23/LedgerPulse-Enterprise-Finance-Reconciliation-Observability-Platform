package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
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

@SpringBootTest(properties = {
        "app.security.demo-capacity=4",
        "billing.reconciliation.worker-enabled=true",
        "billing.reconciliation.poll-delay-ms=100"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class WorkspaceSecurityTest extends ApiAuthFixture {
    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;

    @Test
    void requiresLoginAndCsrfAndRejectsInvalidCredentials() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/api/dashboard/summary").header("X-Operator-Id", "ops-lead"))
                .andExpect(status().isUnauthorized());
        var anonymous = csrf(mvc, new MockHttpSession());
        mvc.perform(anonymous.request(post("/api/reconciliation-runs"))).andExpect(status().isUnauthorized());
        mvc.perform(anonymous.request(post("/api/auth/login")
                        .param("username", "ops-lead").param("password", "wrong")))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").session(anonymous.session())
                        .param("username", "ops-lead").param("password", PASSWORD))
                .andExpect(status().isForbidden());

        var analyst = login(mvc, "analyst");
        mvc.perform(analyst.request(get("/api/auth/me")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("ANALYST"));
        mvc.perform(analyst.request(get("/api/audit-logs"))).andExpect(status().isForbidden());
        mvc.perform(analyst.request(get("/actuator/metrics"))).andExpect(status().isForbidden());
        mvc.perform(analyst.request(post("/api/auth/demo"))).andExpect(status().isConflict());
        mvc.perform(analyst.request(post("/api/auth/logout"))).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void authenticatesManagerAndUsesServerIdentityAndProhibitsAnalystResolution() throws Exception {
        var analyst = login(mvc, "analyst");
        var manager = login(mvc, "ops-lead");
        mvc.perform(manager.request(get("/api/auth/me")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("MANAGER"));

        uploadOrder(analyst, "LEGACY-ORDER");
        long runId = start(analyst);
        awaitCompleted(analyst, runId);
        long resultId = exceptionId(analyst, runId, "LEGACY-ORDER");

        String resolve = """
                {"operationalStatus":"RESOLVED","resolutionReason":"verified"}
                """;
        mvc.perform(analyst.request(patch("/api/dashboard/exceptions/" + resultId))
                        .contentType(MediaType.APPLICATION_JSON).content(resolve)
                        .header("X-Operator-Id", "ops-lead"))
                .andExpect(status().isForbidden());
        mvc.perform(manager.request(patch("/api/dashboard/exceptions/" + resultId))
                        .contentType(MediaType.APPLICATION_JSON).content(resolve)
                        .header("X-Operator-Id", "forged"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.operationalStatus").value("RESOLVED"));
        mvc.perform(analyst.request(patch("/api/dashboard/exceptions/" + resultId))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"operationalStatus\":\"OPEN\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(analyst.request(get("/api/dashboard/exceptions/" + resultId + "/events")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].actor").value("ops-lead"));

        JsonNode audit = read(mvc.perform(manager.request(get("/api/audit-logs"))).andExpect(status().isOk()));
        assertThat(audit.findValuesAsText("actor")).contains("analyst", "ops-lead").doesNotContain("forged");
        assertThat(audit.findValuesAsText("action")).contains("IMPORT_COMPLETED", "RECONCILIATION_COMPLETED");
    }

    @Test
    void retriesAnUnacknowledgedDemoWithoutAllocatingAnotherWorkspace() throws Exception {
        var prepared = mvc.perform(get("/api/auth/demo-attempt")).andExpect(status().isNoContent())
                .andReturn().getResponse();
        String cookieHeader = prepared.getHeader("Set-Cookie");
        assertThat(cookieHeader).contains("HttpOnly", "SameSite=Lax", "Path=/api/auth");
        String name = "LEDGERPULSE_DEMO_ATTEMPT";
        var attempt = new Cookie(name, cookieHeader.substring(name.length() + 1).split(";", 2)[0]);
        var first = csrf(mvc, new MockHttpSession());
        var firstResponse = mvc.perform(first.request(post("/api/auth/demo")).cookie(attempt))
                .andExpect(status().isCreated()).andReturn().getResponse();
        assertThat(firstResponse.getHeader("Set-Cookie")).contains("Max-Age=0");
        String workspaceId = json.readTree(firstResponse.getContentAsString()).get("workspaceId").asText();

        // Simulate losing the response and the original session, while retaining the attempt cookie.
        var retry = csrf(mvc, new MockHttpSession());
        mvc.perform(post("/api/auth/demo").session(retry.session()).cookie(attempt)).andExpect(status().isForbidden());
        mvc.perform(retry.request(post("/api/auth/demo")).cookie(attempt)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.workspaceId").value(workspaceId))
                .andExpect(jsonPath("$.role").value("ANALYST"));
    }

    @Test
    void isolatesTwoDemosAndNamedWorkspaceAcrossDirectIdsAndAsyncCsvExports() throws Exception {
        var first = demo();
        var second = demo();
        var manager = login(mvc, "ops-lead");
        String workspace = me(first).get("workspaceId").asText();
        assertThat(me(second).get("workspaceId").asText()).isNotEqualTo(workspace);
        assertThat(me(first).get("role").asText()).isEqualTo("ANALYST");
        mvc.perform(first.request(post("/api/auth/demo"))).andExpect(status().is2xxSuccessful())
                .andExpect(jsonPath("$.workspaceId").value(workspace));

        long jobA = uploadOrder(first, "DEMO-FIRST");
        long jobB = uploadOrder(second, "DEMO-SECOND");
        long runA = start(first);
        long runB = start(second);
        awaitCompleted(first, runA);
        awaitCompleted(second, runB);
        long exceptionA = exceptionId(first, runA, "DEMO-FIRST");
        long exceptionB = exceptionId(second, runB, "DEMO-SECOND");
        assertThat(jobA).isNotEqualTo(jobB);
        assertThat(runA).isNotEqualTo(runB);
        assertThat(exceptionA).isNotEqualTo(exceptionB);

        mvc.perform(second.request(get("/api/imports"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(jobB));
        mvc.perform(second.request(get("/api/imports/" + jobA + "/errors"))).andExpect(status().isNotFound());
        mvc.perform(second.request(get("/api/reconciliation-runs/" + runA))).andExpect(status().isNotFound());
        mvc.perform(second.request(post("/api/reconciliation-runs/" + runA + "/cancel")))
                .andExpect(status().isNotFound());
        mvc.perform(second.request(get("/api/dashboard/summary").param("runId", Long.toString(runA))))
                .andExpect(status().isNotFound());
        mvc.perform(second.request(get("/api/dashboard/exceptions/" + exceptionA + "/events")))
                .andExpect(status().isNotFound());
        mvc.perform(second.request(patch("/api/dashboard/exceptions/" + exceptionA))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"operationalStatus\":\"INVESTIGATING\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(second.request(get("/api/dashboard/exceptions/export").param("runId", Long.toString(runA))))
                .andExpect(status().isNotFound());
        mvc.perform(manager.request(get("/api/reconciliation-runs/" + runA))).andExpect(status().isNotFound());
        mvc.perform(first.request(get("/api/audit-logs"))).andExpect(status().isForbidden());
        var export = mvc.perform(second.request(get("/api/dashboard/exceptions/export")))
                .andExpect(request().asyncStarted()).andReturn();
        String exported = mvc.perform(asyncDispatch(export)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(exported).contains("DEMO-SECOND").doesNotContain("DEMO-FIRST", "LEGACY-ORDER");
        assertThat(read(mvc.perform(manager.request(get("/api/audit-logs")))).findValuesAsText("actor"))
                .noneMatch(actor -> actor.startsWith("demo-"));
    }

    private BrowserSession demo() throws Exception {
        var anonymous = csrf(mvc, new MockHttpSession());
        mvc.perform(anonymous.request(post("/api/auth/demo"))).andExpect(status().isCreated());
        return csrf(mvc, anonymous.session());
    }

    private JsonNode me(BrowserSession session) throws Exception {
        return read(mvc.perform(session.request(get("/api/auth/me"))).andExpect(status().isOk()));
    }

    private long uploadOrder(BrowserSession session, String orderId) throws Exception {
        String csv = """
                order_id,customer_id,order_created_at,amount,currency,expected_settlement_date
                %s,CUSTOMER,2026-01-01T00:00:00Z,100.00,USD,2026-01-03
                """.formatted(orderId);
        var file = new MockMultipartFile("file", "orders.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        return read(mvc.perform(session.request(multipart("/api/imports/orders").file(file)
                        .header("X-Operator-Id", "forged")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"))).get("id").asLong();
    }

    private long start(BrowserSession session) throws Exception {
        return read(mvc.perform(session.request(post("/api/reconciliation-runs")))
                .andExpect(status().isOk())).get("id").asLong();
    }

    private void awaitCompleted(BrowserSession session, long id) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            String state = read(mvc.perform(session.request(get("/api/reconciliation-runs/" + id)))
                    .andExpect(status().isOk())).get("status").asText();
            if (!state.equals("STARTED")) {
                assertThat(state).isEqualTo("COMPLETED");
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Worker did not complete run " + id);
    }

    private long exceptionId(BrowserSession session, long runId, String order) throws Exception {
        var response = read(mvc.perform(session.request(get("/api/dashboard/exceptions")
                        .param("runId", Long.toString(runId))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].orderId").value(order)));
        return response.get("items").get(0).get("id").asLong();
    }

    private JsonNode read(ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsString());
    }
}
