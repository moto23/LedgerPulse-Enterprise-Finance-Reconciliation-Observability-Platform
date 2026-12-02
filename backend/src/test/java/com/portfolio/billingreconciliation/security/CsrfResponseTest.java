package com.portfolio.billingreconciliation.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CsrfResponseTest {
    @Test
    void browserReceivesTokenWhileDiagnosticTextOmitsIt() throws Exception {
        var response = new SessionController.CsrfResponse("X-CSRF-TOKEN", "test-token-for-redaction");
        var mapper = new ObjectMapper();
        var json = mapper.readTree(mapper.writeValueAsBytes(response));

        assertThat(json.get("token").asText()).isEqualTo(response.token());
        assertThat(response.toString()).doesNotContain(response.token());
    }
}
