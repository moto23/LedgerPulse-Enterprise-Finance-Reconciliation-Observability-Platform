package com.portfolio.billingreconciliation.security;

import java.io.Serializable;
import java.security.Principal;
import java.time.OffsetDateTime;

record DemoPrincipal(String username, String schema, OffsetDateTime expiresAt) implements Principal, Serializable {
    @Override
    public String getName() {
        return username;
    }
}
