package com.portfolio.billingreconciliation.security;

import jakarta.servlet.DispatcherType;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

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
        return new BCryptPasswordEncoder();
    }

    @Bean
    UserDetailsService users(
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
        return new InMemoryUserDetailsManager(users);
    }

    private void addUser(List<UserDetails> users, String username, String hash, String role) {
        if (username.isEmpty() && hash.isEmpty()) {
            return;
        }
        if (!username.matches("[a-z0-9][a-z0-9._-]{0,63}") || username.equals("system") || username.startsWith("demo-")
                || !hash.matches("\\$2[aby]\\$(1[0-6])\\$[./A-Za-z0-9]{53}")) {
            throw new IllegalArgumentException("Configure a valid " + role + " username and BCrypt hash (cost 10–16).");
        }
        users.add(User.withUsername(username).password(hash).roles(role).build());
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, HttpSessionSecurityContextRepository contexts,
            HttpSessionCsrfTokenRepository csrfTokens,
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
                        .requestMatchers(HttpMethod.GET, "/api/auth/csrf", "/api/auth/demo-attempt",
                                "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/demo").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/resolutions/*/approve", "/api/resolutions/*/reject",
                                "/api/resolutions/*/execute").hasRole("MANAGER")
                        .requestMatchers("/api/audit-logs", "/api/audit-logs/**", "/actuator/**").hasRole("MANAGER")
                        .requestMatchers("/api/**", "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**")
                                .hasAnyRole("ANALYST", "MANAGER")
                        .anyRequest().denyAll())
                .formLogin(login -> login.loginPage("/api/auth/login").loginProcessingUrl("/api/auth/login")
                        .successHandler((request, response, user) -> response.setStatus(204))
                        .failureHandler((request, response, failure) -> response.setStatus(401)))
                .logout(logout -> logout.logoutUrl("/api/auth/logout")
                        .logoutSuccessHandler((request, response, authentication) -> response.setStatus(204)))
                .addFilterAfter(new WorkspaceRequestFilter(training), AnonymousAuthenticationFilter.class)
                .build();
    }
}
