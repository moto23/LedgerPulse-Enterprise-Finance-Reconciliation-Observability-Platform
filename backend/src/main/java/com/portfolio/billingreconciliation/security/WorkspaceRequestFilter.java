package com.portfolio.billingreconciliation.security;

import com.portfolio.billingreconciliation.service.OperatorContext;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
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

    WorkspaceRequestFilter(boolean training) {
        this.namedWorkspace = training ? WorkspaceContext.TRAINING : WorkspaceContext.LEGACY;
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
            if (!demo.expiresAt().isAfter(OffsetDateTime.now())) {
                var session = request.getSession(false);
                if (session != null) {
                    session.invalidate();
                }
                SecurityContextHolder.clearContext();
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            schema = demo.schema();
        }
        try (var ignored = WorkspaceContext.open(schema)) {
            OperatorContext.setActor(authentication.getName());
            chain.doFilter(request, response);
        } finally {
            OperatorContext.clear();
        }
    }
}
