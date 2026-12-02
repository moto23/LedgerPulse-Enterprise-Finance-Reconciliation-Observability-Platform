package com.portfolio.billingreconciliation.security;

import jakarta.servlet.DispatcherType;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import com.portfolio.billingreconciliation.workspace.WorkspaceCatalog;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    @Bean
    HttpSessionSecurityContextRepository securityContexts() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    HttpSessionCsrfTokenRepository csrfTokens() {
        return new HttpSessionCsrfTokenRepository();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        var encoder = new DelegatingPasswordEncoder("pbkdf2-v1",
                Map.of("pbkdf2-v1", Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8()));
        var legacy = new BCryptPasswordEncoder();
        encoder.setDefaultPasswordEncoderForMatches(new PasswordEncoder() {
            public String encode(CharSequence raw) { return legacy.encode(raw); }
            public boolean matches(CharSequence raw, String encoded) {
                return raw.toString().getBytes(StandardCharsets.UTF_8).length <= 72 && legacy.matches(raw, encoded);
            }
        });
        return encoder;
    }

    @Bean
    UserDetailsService users(
            NamedAccounts accounts,
            @Value("${app.security.analyst-username:}") String analyst,
            @Value("${app.security.analyst-password-hash:}") String analystHash,
            @Value("${app.security.manager-username:}") String manager,
            @Value("${app.security.manager-password-hash:}") String managerHash) {
        List<UserDetails> users = new ArrayList<>();
        addUser(users, analyst, analystHash, "ANALYST");
        addUser(users, manager, managerHash, "MANAGER");
        if (users.size() == 2 && analyst.equalsIgnoreCase(manager)) {
            throw new IllegalArgumentException("Analyst and manager require distinct usernames.");
        }
        return identifier -> {
            if (identifier.length() <= 254) {
                String normalized = identifier.strip().toLowerCase(Locale.ROOT);
                for (UserDetails user : users) {
                    if (user.getUsername().equals(normalized)) {
                        String role = user.getAuthorities().contains(NamedSessions.MANAGER) ? "MANAGER" : "ANALYST";
                        return new CredentialUser(user.getUsername(), user.getPassword(), role);
                    }
                }
                if (NamedAccounts.validEmail(normalized) || WorkspaceContext.isNamedSchema(normalized)) {
                    NamedAccounts.Account account = accounts.find(normalized);
                    if (account != null) return new CredentialUser(account.workspace(), account.hash(), "ANALYST");
                }
            }
            throw new UsernameNotFoundException("Account unavailable");
        };
    }

    private void addUser(List<UserDetails> users, String username, String hash, String role) {
        if (username.isEmpty() && hash.isEmpty()) {
            return;
        }
        if (!username.matches("[a-z0-9][a-z0-9._-]{0,63}") || username.equals("system")
                || username.startsWith("demo-") || WorkspaceContext.isNamedSchema(username)
                || !hash.matches("\\$2[aby]\\$(1[0-6])\\$[./A-Za-z0-9]{53}")) {
            throw new IllegalArgumentException("Configure a valid " + role + " username and BCrypt hash (cost 10–16).");
        }
        users.add(new CredentialUser(username, hash, role));
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, HttpSessionSecurityContextRepository contexts,
            HttpSessionCsrfTokenRepository csrfTokens, NamedSessions sessions, WorkspaceCatalog catalog,
            @Value("${app.security.private-training:false}") boolean training) throws Exception {
        return http
                .cors(Customizer.withDefaults())
                .csrf(csrf -> csrf.csrfTokenRepository(csrfTokens))
                .securityContext(context -> context.securityContextRepository(contexts))
                .requestCache(cache -> cache.disable())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, failure) -> response.setStatus(401)))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/csrf", "/api/auth/demo-attempt", "/api/auth/options",
                                "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/demo", "/api/auth/register").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/resolutions/*/approve", "/api/resolutions/*/reject",
                                "/api/resolutions/*/execute").access((authentication, request) -> new AuthorizationDecision(
                                authentication.get().getAuthorities().contains(NamedSessions.MANAGER)
                                        && sessions.fresh(request.getRequest())))
                        .requestMatchers("/api/audit-logs", "/api/audit-logs/**", "/actuator/**").hasRole("MANAGER")
                        .requestMatchers("/api/**", "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**")
                                .hasAnyRole("ANALYST", "MANAGER")
                        .anyRequest().denyAll())
                .formLogin(login -> login.loginPage("/api/auth/login").loginProcessingUrl("/api/auth/login")
                        .successHandler((request, response, user) -> {
                            sessions.login(request, response, user);
                            response.setStatus(204);
                        })
                        .failureHandler((request, response, failure) -> response.setStatus(401)))
                .logout(logout -> logout.logoutUrl("/api/auth/logout")
                        .addLogoutHandler(sessions::logout)
                        .logoutSuccessHandler((request, response, authentication) -> response.setStatus(204)))
                .addFilterBefore(sessions.filter(), CsrfFilter.class)
                .addFilterAfter(new WorkspaceRequestFilter(training, catalog), AnonymousAuthenticationFilter.class)
                .build();
    }
}
