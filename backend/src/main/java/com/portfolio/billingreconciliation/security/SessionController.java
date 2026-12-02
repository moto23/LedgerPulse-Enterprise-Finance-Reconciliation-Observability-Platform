package com.portfolio.billingreconciliation.security;

import com.portfolio.billingreconciliation.workspace.WorkspaceCatalog;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
class SessionController {
    private final WorkspaceCatalog catalog;
    private final HttpSessionSecurityContextRepository contexts;
    private final HttpSessionCsrfTokenRepository csrfTokens;

    SessionController(WorkspaceCatalog catalog, HttpSessionSecurityContextRepository contexts,
            HttpSessionCsrfTokenRepository csrfTokens) {
        this.catalog = catalog;
        this.contexts = contexts;
        this.csrfTokens = csrfTokens;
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

    @PostMapping("/demo")
    ResponseEntity<UserSession> demo(Authentication current, HttpServletRequest request, HttpServletResponse response) {
        if (current != null && !(current.getPrincipal() instanceof DemoPrincipal)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Sign out before starting a demo.");
        }
        if (current != null) {
            return ResponseEntity.ok(me(current));
        }
        var workspace = catalog.createDemo();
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
        return ResponseEntity.status(HttpStatus.CREATED).body(me(authentication));
    }

    record CsrfResponse(String headerName, String token) {
        @Override public String toString() {
            return "CsrfResponse[headerName=" + headerName + "]";
        }
    }
    record UserSession(String username, String role, String workspaceId, boolean demo, OffsetDateTime expiresAt) {}
}
