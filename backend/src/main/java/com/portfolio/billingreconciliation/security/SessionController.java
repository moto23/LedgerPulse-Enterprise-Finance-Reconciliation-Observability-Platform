package com.portfolio.billingreconciliation.security;

import com.portfolio.billingreconciliation.workspace.WorkspaceCatalog;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
class SessionController {
    private static final String DEMO_ATTEMPT = "LEDGERPULSE_DEMO_ATTEMPT";
    private final WorkspaceCatalog catalog;
    private final HttpSessionSecurityContextRepository contexts;
    private final HttpSessionCsrfTokenRepository csrfTokens;
    private final boolean secureCookies;

    SessionController(WorkspaceCatalog catalog, HttpSessionSecurityContextRepository contexts,
            HttpSessionCsrfTokenRepository csrfTokens,
            @Value("${server.servlet.session.cookie.secure:false}") boolean secureCookies) {
        this.catalog = catalog;
        this.contexts = contexts;
        this.csrfTokens = csrfTokens;
        this.secureCookies = secureCookies;
    }

    @GetMapping("/csrf")
    CsrfResponse csrf(CsrfToken token) {
        return new CsrfResponse(token.getHeaderName(), token.getToken());
    }

    @GetMapping("/me")
    UserSession me(Authentication authentication) {
        boolean manager = authentication.getAuthorities().contains(new SimpleGrantedAuthority("ROLE_MANAGER"));
        if (authentication.getPrincipal() instanceof DemoPrincipal demo) {
            return new UserSession(demo.username(), "ANALYST", demo.schema(), true, demo.expiresAt());
        }
        return new UserSession(authentication.getName(), manager ? "MANAGER" : "ANALYST",
                WorkspaceContext.schema(), false, null);
    }

    @GetMapping("/demo-attempt")
    ResponseEntity<Void> prepareDemo(@CookieValue(name = DEMO_ATTEMPT, required = false) String attempt,
            HttpServletResponse response) {
        if (attempt == null || !attempt.matches("[a-f0-9]{32}")) {
            demoCookie(response, UUID.randomUUID().toString().replace("-", ""), Duration.ofHours(2));
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/demo")
    ResponseEntity<UserSession> demo(Authentication current, HttpServletRequest request, HttpServletResponse response,
            @CookieValue(name = DEMO_ATTEMPT, required = false) String attempt) {
        if (current != null && !(current.getPrincipal() instanceof DemoPrincipal)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Sign out before starting a demo.");
        }
        if (current != null) {
            if (attempt != null) demoCookie(response, "", Duration.ZERO);
            return ResponseEntity.ok(me(current));
        }
        if (attempt != null && !attempt.matches("[a-f0-9]{32}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid demo attempt.");
        }
        WorkspaceCatalog.DemoWorkspace workspace;
        try {
            workspace = catalog.createDemo(attempt);
        } catch (ResponseStatusException error) {
            if (error.getStatusCode() == HttpStatus.GONE) demoCookie(response, "", Duration.ZERO);
            throw error;
        }
        var principal = new DemoPrincipal("demo-" + workspace.schema().substring("demo_".length()),
                workspace.schema(), workspace.expiresAt());
        var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_ANALYST")));
        request.getSession();
        request.changeSessionId();
        csrfTokens.saveToken(null, request, response);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        if (attempt != null) demoCookie(response, "", Duration.ZERO);
        return ResponseEntity.status(HttpStatus.CREATED).body(me(authentication));
    }

    private void demoCookie(HttpServletResponse response, String value, Duration lifetime) {
        var cookie = ResponseCookie.from(DEMO_ATTEMPT, value).httpOnly(true).secure(secureCookies)
                .sameSite("Lax").path("/api/auth").maxAge(lifetime).build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    record CsrfResponse(String headerName, String token) {
        @Override public String toString() {
            return "CsrfResponse[headerName=" + headerName + "]";
        }
    }
    record UserSession(String username, String role, String workspaceId, boolean demo, OffsetDateTime expiresAt) {}
}
