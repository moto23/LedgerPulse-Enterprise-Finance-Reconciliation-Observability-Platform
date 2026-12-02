package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@EnabledIfSystemProperty(named = "testcontainers.enabled", matches = "true")
@SpringBootTest(properties = {"app.security.persistent-auth=true", "app.security.named-account-capacity=2",
        "server.servlet.session.cookie.secure=true", "app.security.demo-capacity=2"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PostgresNamedAuthenticationTest extends ApiAuthFixture {
    @Container static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired @Qualifier("physicalDataSource") DataSource physical;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", postgres::getJdbcUrl);
        properties.add("spring.datasource.username", postgres::getUsername);
        properties.add("spring.datasource.password", postgres::getPassword);
        properties.add("spring.datasource.driver-class-name", postgres::getDriverClassName);
        properties.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.PostgreSQLDialect");
    }

    @Test
    void registersAndSignsInAnAnalystAndRevokesAllDeviceCredentialsOnPasswordChange() throws Exception {
        JdbcTemplate sql = new JdbcTemplate(physical);
        String password = "Amber! " + "open space ".repeat(7) + "atlas";
        var anonymous = csrf(mvc, new MockHttpSession());
        byte[] valid = registration("Case.Analyst@example.test", password, password);
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(valid))
                .andExpect(status().isForbidden());
        mvc.perform(anonymous.request(post("/api/auth/register")).contentType(MediaType.APPLICATION_JSON)
                .content(registration("case.analyst@example.test", "Password123456789!", "Password123456789!")))
                .andExpect(status().isBadRequest());
        mvc.perform(anonymous.request(post("/api/auth/register")).contentType(MediaType.APPLICATION_JSON)
                .content(registration("case.analyst@example.test", password, "different confirmation")))
                .andExpect(status().isBadRequest());
        mvc.perform(anonymous.request(post("/api/auth/register")).contentType(MediaType.APPLICATION_JSON)
                .content(registration("invalid@", password, password)))
                .andExpect(status().isBadRequest());
        String initialSession = anonymous.session().getId();
        var registration = mvc.perform(anonymous.request(post("/api/auth/register")).contentType(MediaType.APPLICATION_JSON).content(valid))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.role").value("ANALYST"))
                .andExpect(jsonPath("$.emailVerified").value(false)).andReturn().getResponse();
        assertThat(anonymous.session().getId()).isNotEqualTo(initialSession);
        Cookie registered = registration.getCookie("LEDGERPULSE_SESSION");
        assertThat(registered).isNotNull();
        assertThat(registered.isHttpOnly() && registered.getSecure()).isTrue();
        mvc.perform(get("/api/auth/me").cookie(registered)).andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ANALYST"));
        var outsider = csrf(mvc, new MockHttpSession());
        mvc.perform(outsider.request(post("/api/auth/register")).contentType(MediaType.APPLICATION_JSON)
                .content(registration("case.analyst@example.TEST", password, password)))
                .andExpect(status().isConflict());
        String workspace = sql.queryForObject("select workspace from public.named_account where email=?", String.class,
                "case.analyst@example.test");
        assertThat(workspace).matches("acct_[a-f0-9]{32}");
        assertThat(sql.queryForObject("select password_hash from public.named_account where workspace=?", String.class, workspace))
                .startsWith("{pbkdf2-v1}").doesNotContain(password);
        mvc.perform(outsider.request(post("/api/auth/login")).param("username", "case.analyst@example.test")
                .param("password", password.substring(0, 72))).andExpect(status().isUnauthorized());

        Cookie browser = namedLogin("CASE.ANALYST@example.test", password, false);
        Cookie remembered = namedLogin("case.analyst@example.test", password, true);
        assertThat(browser.getMaxAge()).isEqualTo(-1);
        assertThat(remembered.getMaxAge()).isEqualTo(30 * 24 * 60 * 60);
        assertThat(sql.queryForList("select digest from public.named_session", String.class))
                .contains(digest(remembered.getValue())).doesNotContain(remembered.getValue());
        mvc.perform(get("/api/auth/me").cookie(remembered)).andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ANALYST")).andExpect(jsonPath("$.workspaceId").value(workspace))
                .andExpect(jsonPath("$.emailVerified").value(false)).andExpect(jsonPath("$.displayName").value("Case Analyst"));
        mvc.perform(get("/api/audit-logs").cookie(remembered)).andExpect(status().isForbidden());
        mvc.perform(get("/api/reconciliation-runs/latest").cookie(remembered)).andExpect(status().isNoContent());
        var elected = csrf(mvc, new MockHttpSession());
        mvc.perform(elected.request(patch("/api/auth/profile")).cookie(remembered)
                .contentType(MediaType.APPLICATION_JSON).content("{\"fullName\":\"Updated Analyst\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("Updated Analyst"));
        String newPassword = "Mist across blue rooftops! 45";
        mvc.perform(elected.request(post("/api/auth/password")).cookie(remembered).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("currentPassword", password, "password", newPassword, "confirmPassword", newPassword))))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").cookie(remembered)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(browser)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(registered)).andExpect(status().isUnauthorized());
        Cookie changed = namedLogin("case.analyst@example.test", newPassword, true);
        Cookie expired = namedLogin("case.analyst@example.test", newPassword, false);
        sql.update("update public.named_session set expires_at=current_timestamp where digest=?", digest(expired.getValue()));
        mvc.perform(get("/api/auth/me").cookie(expired)).andExpect(status().isUnauthorized());
        sql.update("update public.named_account set enabled=false where workspace=?", workspace);
        mvc.perform(get("/api/auth/me").cookie(changed)).andExpect(status().isUnauthorized());

        var second = csrf(mvc, new MockHttpSession());
        mvc.perform(second.request(post("/api/auth/register")).contentType(MediaType.APPLICATION_JSON)
                .content(registration("second@example.test", password, password))).andExpect(status().isCreated());
        var third = csrf(mvc, new MockHttpSession());
        mvc.perform(third.request(post("/api/auth/register")).contentType(MediaType.APPLICATION_JSON)
                .content(registration("third@example.test", password, password))).andExpect(status().isTooManyRequests());
        assertThat(sql.queryForObject("select count(*) from public.named_account", Long.class)).isEqualTo(2);
    }

    @Test
    void managerCannotRememberAndLogoutRevokesTheDevice() throws Exception {
        Cookie manager = namedLogin("ops-lead", PASSWORD, true);
        assertThat(manager.getMaxAge()).isEqualTo(-1);
        mvc.perform(get("/api/auth/me").cookie(manager)).andExpect(status().isOk()).andExpect(jsonPath("$.role").value("MANAGER"));
        var csrf = csrf(mvc, new MockHttpSession());
        new JdbcTemplate(physical).update("update public.named_session set signed_in_at=current_timestamp - interval '16 minutes' where digest=?",
                digest(manager.getValue()));
        mvc.perform(csrf.request(post("/api/resolutions/1488932c-a251-4243-b85e-8100041bd00a/approve")).cookie(manager))
                .andExpect(status().isForbidden());
        mvc.perform(csrf.request(post("/api/auth/logout")).cookie(manager)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").cookie(manager)).andExpect(status().isUnauthorized());
    }

    private Cookie namedLogin(String username, String password, boolean remember) throws Exception {
        var browser = csrf(mvc, new MockHttpSession());
        String initial = browser.session().getId();
        var response = mvc.perform(browser.request(post("/api/auth/login")).param("username", username)
                        .param("password", password).param("remember", String.valueOf(remember)))
                .andExpect(status().isNoContent()).andReturn().getResponse();
        assertThat(browser.session().getId()).isNotEqualTo(initial);
        Cookie cookie = response.getCookie("LEDGERPULSE_SESSION");
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly() && cookie.getSecure()).isTrue();
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Lax");
        return cookie;
    }

    private byte[] registration(String email, String password, String confirmation) throws Exception {
        return json.writeValueAsBytes(Map.of("email", email, "password", password,
                "confirmPassword", confirmation, "fullName", "Case Analyst", "role", "MANAGER"));
    }

    private static String digest(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
