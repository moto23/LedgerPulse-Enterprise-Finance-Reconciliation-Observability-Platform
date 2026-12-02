package com.portfolio.billingreconciliation.security;

import com.portfolio.billingreconciliation.service.OperatorContext;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import com.portfolio.billingreconciliation.workspace.WorkspaceCatalog;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.OffsetDateTime;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

final class WorkspaceRequestFilter extends OncePerRequestFilter {
    private final String namedWorkspace;
    private final WorkspaceCatalog catalog;

    WorkspaceRequestFilter(boolean training, WorkspaceCatalog catalog) {
        this.namedWorkspace = training ? WorkspaceContext.TRAINING : WorkspaceContext.LEGACY;
        this.catalog = catalog;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            chain.doFilter(request, response);
            return;
        }
        String schema = namedWorkspace;
        if (authentication.getPrincipal() instanceof DemoPrincipal demo) {
            if (!demo.expiresAt().isAfter(OffsetDateTime.now()) || !catalog.activeDemo(demo.schema())) {
                var session = request.getSession(false);
                if (session != null) {
                    session.invalidate();
                }
                SecurityContextHolder.clearContext();
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            schema = demo.schema();
        } else if (WorkspaceContext.isNamedSchema(authentication.getName())) {
            schema = authentication.getName();
            String method = request.getMethod();
            String path = request.getServletPath();
            if (java.util.Set.of("POST", "PUT", "PATCH", "DELETE").contains(method)
                    && !path.startsWith("/api/auth/") && !path.endsWith("/resolution-simulation")
                    && !path.endsWith("/ai-investigation") && catalog.namedWorkspaceAtCapacity(schema)) {
                response.setStatus(507);
                return;
            }
        }
        try (var ignored = WorkspaceContext.open(schema)) {
            OperatorContext.setActor(authentication.getName());
            chain.doFilter(request, response);
        } finally {
            OperatorContext.clear();
        }
    }
}
