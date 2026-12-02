package com.portfolio.billingreconciliation.security;

import java.io.Serial;
import java.util.List;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

final class CredentialUser extends User {
    @Serial private static final long serialVersionUID = 1L;
    private final String fingerprint;

    CredentialUser(String username, String passwordHash, String role) {
        super(username, passwordHash, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        this.fingerprint = NamedAccounts.digest(passwordHash);
    }

    String fingerprint() { return fingerprint; }
}
