package com.portfolio.billingreconciliation;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

abstract class ApiAuthFixture {
    static final String PASSWORD = "isolated-fixture-password";
    private static final String HASH = new BCryptPasswordEncoder().encode(PASSWORD);

    @DynamicPropertySource
    static void testCredentials(DynamicPropertyRegistry properties) {
        properties.add("app.security.analyst-username", () -> "analyst");
        properties.add("app.security.analyst-password-hash", () -> HASH);
        properties.add("app.security.manager-username", () -> "ops-lead");
        properties.add("app.security.manager-password-hash", () -> HASH);
    }

    static BrowserSession login(MockMvc mvc, String username) throws Exception {
        var initial = csrf(mvc, new MockHttpSession());
        mvc.perform(initial.request(post("/api/auth/login").param("username", username).param("password", PASSWORD)))
                .andExpect(status().isNoContent());
        return csrf(mvc, initial.session());
    }

    static BrowserSession csrf(MockMvc mvc, MockHttpSession session) throws Exception {
        String body = mvc.perform(get("/api/auth/csrf").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var json = new ObjectMapper().readTree(body);
        return new BrowserSession(session, json.get("headerName").asText(), json.get("token").asText());
    }

    record BrowserSession(MockHttpSession session, String header, String token) {
        MockHttpServletRequestBuilder request(MockHttpServletRequestBuilder request) {
            return request.session(session).header(header, token);
        }
    }
}
