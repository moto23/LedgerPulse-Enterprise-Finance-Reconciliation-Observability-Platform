package com.portfolio.billingreconciliation.security;

import com.portfolio.billingreconciliation.workspace.WorkspaceCatalog;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
class NamedAccounts {
    private static final Set<String> COMMON = Set.of("password", "passwordpassword", "qwerty", "qwertyuiop",
            "letmein", "letmeinletmein", "welcome", "admin", "administrator", "passwordispassword",
            "correcthorsebatterystaple", "iloveyou", "iloveyouiloveyou", "thisisapassword", "ledgerpulse");
    private final JdbcTemplate jdbc;
    private final WorkspaceCatalog catalog;
    private final TransactionTemplate transaction;
    private final PasswordEncoder passwords;
    private final int capacity;

    NamedAccounts(@Qualifier("physicalDataSource") DataSource physical, WorkspaceCatalog catalog,
            PasswordEncoder passwords, @Value("${app.security.persistent-auth:false}") boolean persistent,
            @Value("${app.security.named-account-capacity:0}") int capacity) {
        this.jdbc = new JdbcTemplate(physical);
        this.catalog = catalog;
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(physical));
        this.passwords = passwords;
        this.capacity = persistent ? Math.clamp(capacity, 0, 5) : 0;
    }

    boolean registrationEnabled() { return capacity > 0; }

    Account find(String identifier) {
        String column = WorkspaceContext.isNamedSchema(identifier) ? "workspace" : "email";
        var accounts = jdbc.query("""
                select a.workspace, a.email, a.display_name, a.password_hash
                from public.named_account a join public.workspace_catalog w on w.schema_name=a.workspace
                join information_schema.schemata s on s.schema_name=a.workspace
                where a.enabled and a.%s=?
                """.formatted(column), (r, n) -> new Account(r.getString(1), r.getString(2),
                r.getString(3), r.getString(4)), identifier);
        return accounts.isEmpty() ? null : accounts.getFirst();
    }

    void register(String displayName, String email, String password, String confirmation, String invite) {
        if (!registrationEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        displayName = name(displayName);
        email = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
        if (!validEmail(email)) throw invalid("Enter a valid email address of up to 254 characters.");
        validatePassword(password, confirmation, email, displayName);
        if (invite == null || !invite.matches("[A-Za-z0-9_-]{43}")) throw declined();
        String inviteDigest = digest(invite);
        if (jdbc.queryForList("""
                select digest from public.account_invite
                where digest=? and used_at is null and expires_at > current_timestamp
                """, String.class, inviteDigest).isEmpty()) throw declined();
        String hash = passwords.encode(password);
        String workspace = "acct_" + inviteDigest.substring(0, 32);
        String accountEmail = email;
        String accountName = displayName;
        transaction.executeWithoutResult(status -> {
            if (jdbc.queryForList("""
                    select schema_name from public.workspace_catalog
                    where schema_name='public' for update skip locked
                    """, String.class).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Account setup is busy. Try again shortly.");
            }
            if (jdbc.update("""
                    update public.account_invite set used_at=current_timestamp
                    where digest=? and used_at is null and expires_at > current_timestamp
                    """, inviteDigest) != 1 || !jdbc.queryForList("select email from public.named_account where email=?",
                    String.class, accountEmail).isEmpty()) throw declined();
            long retained = jdbc.queryForList("select schema_name from information_schema.schemata where schema_name like 'acct%'",
                    String.class).stream().filter(WorkspaceContext::isNamedSchema).filter(s -> !s.equals(workspace)).count();
            if (retained >= capacity) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Account capacity reached.");
            // Flyway can leave an unregistered schema on interruption. This invite always resumes the same allocation.
            catalog.provisionNamedWorkspace(workspace);
            jdbc.update("insert into public.named_account(workspace,email,display_name,password_hash) values (?,?,?,?)",
                    workspace, accountEmail, accountName, hash);
            audit(workspace, "ACCOUNT_CREATED");
        });
    }

    void rename(String principal, String displayName) {
        requireAccount(principal);
        transaction.executeWithoutResult(status -> {
            if (jdbc.update("update public.named_account set display_name=? where workspace=? and enabled",
                    name(displayName), principal) != 1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            audit(principal, "PROFILE_UPDATED");
        });
    }

    void changePassword(String principal, String current, String next, String confirmation) {
        Account account = requireAccount(principal);
        if (current == null || current.length() > 512 || !passwords.matches(current, account.hash())) {
            throw invalid("Current password is incorrect.");
        }
        validatePassword(next, confirmation, account.email(), account.displayName());
        if (current.equals(next)) throw invalid("Choose a different password.");
        String newHash = passwords.encode(next);
        transaction.executeWithoutResult(status -> {
            if (jdbc.update("""
                    update public.named_account set password_hash=?
                    where workspace=? and password_hash=? and enabled
                    """, newHash, principal, account.hash()) != 1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            jdbc.update("delete from public.named_session where principal=?", principal);
            audit(principal, "PASSWORD_CHANGED");
        });
    }

    void audit(String principal, String action) {
        jdbc.update("insert into public.account_auth_event(principal,action) values (?,?)", principal, action);
        jdbc.update("""
                delete from public.account_auth_event where id in (
                    select id from public.account_auth_event where principal=? order by id desc offset 50
                )
                """, principal);
    }

    private Account requireAccount(String principal) {
        Account account = WorkspaceContext.isNamedSchema(principal) ? find(principal) : null;
        if (account == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This account is managed by the deployment operator.");
        return account;
    }

    private static String name(String value) {
        value = value == null ? "" : value.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > 100 || value.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("Enter a full name of up to 100 characters.");
        }
        return value;
    }

    private static boolean validEmail(String email) {
        int at = email.indexOf('@');
        return at > 0 && at <= 64 && email.length() <= 254 && !email.contains("..")
                && !email.startsWith(".") && email.charAt(at - 1) != '.'
                && email.matches("[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+");
    }

    private static void validatePassword(String password, String confirmation, String email, String name) {
        int size = password == null ? 0 : password.codePointCount(0, password.length());
        if (size < 15 || size > 128) throw invalid("Use a password of 15 to 128 characters.");
        if (!password.equals(confirmation)) throw invalid("Passwords must match.");
        String lower = password.toLowerCase(Locale.ROOT).strip();
        String letters = lower.replaceAll("[^a-z]", "");
        String compact = lower.replaceAll("[^a-z0-9]", "");
        if (COMMON.contains(letters) || lower.equals(email) || lower.equals(name.toLowerCase(Locale.ROOT))
                || compact.matches("(\\d{1,4}|[a-z])\\1{4,}")) {
            throw invalid("Choose a less common password or passphrase.");
        }
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException declined() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Account could not be created with those details.");
    }

    record Account(String workspace, String email, String displayName, String hash) {
        @Override public String toString() { return "Named account " + workspace; }
    }
}
