package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;

@Component
class CaseAssignees {
    private final UserDetailsService accounts;

    CaseAssignees(UserDetailsService accounts) {
        this.accounts = accounts;
    }

    void requireMember(String name) {
        if (name == null || name.isBlank()) {
            return;
        }
        if (WorkspaceContext.LEGACY.equals(WorkspaceContext.schema()) || WorkspaceContext.TRAINING.equals(WorkspaceContext.schema())) {
            try {
                if (accounts.loadUserByUsername(name).getUsername().equals(name)) {
                    return;
                }
            } catch (UsernameNotFoundException ignored) {
                // Use the same error for unknown and out-of-workspace names.
            }
        } else if (name.equals(OperatorContext.actor())) {
            return;
        }
        throw new IllegalArgumentException("Assignee must be a member of the current workspace.");
    }
}
