package com.portfolio.billingreconciliation.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.filter.OncePerRequestFilter;

@Service
class NamedSessions {
    static final String COOKIE = "LEDGERPULSE_SESSION";
    static final SimpleGrantedAuthority MANAGER = new SimpleGrantedAuthority("ROLE_MANAGER");
    private static final String FRESH = NamedSessions.class.getName() + ".fresh";
    private static final String SIGNED_IN = NamedSessions.class.getName() + ".signedIn";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final UserDetailsService users;
    private final NamedAccounts accounts;
    private final HttpSessionSecurityContextRepository contexts;
    private final boolean enabled;
    private final boolean secure;
    private final Duration normal;

    NamedSessions(@Qualifier("physicalDataSource") DataSource physical, UserDetailsService users, NamedAccounts accounts,
            HttpSessionSecurityContextRepository contexts, @Value("${app.security.persistent-auth:false}") boolean enabled,
            @Value("${server.servlet.session.cookie.secure:false}") boolean secure,
            @Value("${server.servlet.session.timeout:30m}") Duration normal) {
        this.jdbc = new JdbcTemplate(physical);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(physical));
        this.users = users;
        this.accounts = accounts;
        this.contexts = contexts;
        this.enabled = enabled;
        this.secure = secure;
        if (normal.isZero() || normal.isNegative() || normal.compareTo(Duration.ofHours(24)) > 0) {
            throw new IllegalArgumentException("Normal session timeout must be positive and at most 24 hours.");
        }
        this.normal = normal;
    }

    void login(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (!enabled) {
            request.getSession().setAttribute(SIGNED_IN, now);
            return;
        }
        String principal = authentication.getName();
        String credential = ((CredentialUser) authentication.getPrincipal()).fingerprint();
        boolean remember = "true".equals(request.getParameter("remember"))
                && !authentication.getAuthorities().contains(MANAGER);
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        Duration lifetime = remember ? Duration.ofDays(30) : normal;
        transaction.executeWithoutResult(status -> {
            // Bound retained devices across concurrent successful logins, including overlapping releases.
            jdbc.queryForObject("select schema_name from public.workspace_catalog where schema_name='public' for update", String.class);
            removeCookieSession(request);
            jdbc.update("delete from public.named_session where principal=? and expires_at <= current_timestamp", principal);
            jdbc.update("""
                    insert into public.named_session(digest,principal,credential_digest,signed_in_at,expires_at)
                    values (?,?,?,?,?)
                    """, NamedAccounts.digest(token), principal, credential, now, now.plus(lifetime));
            jdbc.update("""
                    delete from public.named_session where digest in (
                        select digest from public.named_session where principal=?
                        order by signed_in_at desc, digest desc offset 4
                    )
                    """, principal);
            accounts.audit(principal, "SIGN_IN");
        });
        // A named principal must always be revalidated against its durable credential.
        contexts.saveContext(SecurityContextHolder.createEmptyContext(), request, response);
        cookie(response, token, remember ? lifetime : Duration.ofSeconds(-1));
    }

    void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        if (!enabled) return;
        transaction.executeWithoutResult(status -> {
            removeCookieSession(request);
            if (authentication != null && !(authentication.getPrincipal() instanceof DemoPrincipal)) {
                accounts.audit(authentication.getName(), "SIGN_OUT");
            }
        });
        clearCookie(response);
    }

    void clearCookie(HttpServletResponse response) {
        if (enabled) cookie(response, "", Duration.ZERO);
    }

    boolean fresh(HttpServletRequest request) {
        if (enabled) return Boolean.TRUE.equals(request.getAttribute(FRESH));
        var session = request.getSession(false);
        return session != null && session.getAttribute(SIGNED_IN) instanceof OffsetDateTime signedIn
                && signedIn.plusMinutes(15).isAfter(OffsetDateTime.now(ZoneOffset.UTC));
    }

    boolean enabled() { return enabled; }

    OncePerRequestFilter filter() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws IOException, ServletException {
                if (enabled) restore(request, response);
                chain.doFilter(request, response);
            }
        };
    }

    private void restore(HttpServletRequest request, HttpServletResponse response) {
        var context = SecurityContextHolder.getContext();
        if (context.getAuthentication() != null && !(context.getAuthentication().getPrincipal() instanceof DemoPrincipal)) {
            SecurityContextHolder.clearContext();
        }
        String token = readCookie(request);
        if (token == null) return;
        var rows = jdbc.query("""
                select principal, credential_digest, signed_in_at from public.named_session
                where digest=? and expires_at > current_timestamp
                """, (row, n) -> new StoredSession(row.getString(1), row.getString(2),
                row.getObject(3, OffsetDateTime.class)), NamedAccounts.digest(token));
        if (rows.isEmpty()) {
            clearCookie(response);
            return;
        }
        var stored = rows.getFirst();
        UserDetails current;
        try {
            current = users.loadUserByUsername(stored.principal());
        } catch (UsernameNotFoundException ignored) {
            clearCookie(response);
            return;
        }
        if (!current.isEnabled() || !NamedAccounts.digest(current.getPassword()).equals(stored.credentialDigest())) {
            clearCookie(response);
            return;
        }
        var restored = SecurityContextHolder.createEmptyContext();
        restored.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(current.getUsername(),
                null, current.getAuthorities()));
        SecurityContextHolder.setContext(restored);
        request.setAttribute(FRESH, stored.signedIn().plusMinutes(15).isAfter(OffsetDateTime.now(ZoneOffset.UTC)));
    }

    private void removeCookieSession(HttpServletRequest request) {
        String token = readCookie(request);
        if (token != null) jdbc.update("delete from public.named_session where digest=?", NamedAccounts.digest(token));
    }

    private static String readCookie(HttpServletRequest request) {
        if (request.getCookies() == null) return null;
        for (Cookie cookie : request.getCookies()) {
            if (COOKIE.equals(cookie.getName()) && cookie.getValue().matches("[A-Za-z0-9_-]{43}")) return cookie.getValue();
        }
        return null;
    }

    private void cookie(HttpServletResponse response, String value, Duration age) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, value).httpOnly(true)
                .secure(secure).sameSite("Lax").path("/").maxAge(age).build().toString());
    }

    private record StoredSession(String principal, String credentialDigest, OffsetDateTime signedIn) {}
}
