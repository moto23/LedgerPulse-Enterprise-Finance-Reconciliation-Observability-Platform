package com.portfolio.billingreconciliation.workspace;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WorkspaceCatalog {
    private final DataSource physicalDataSource;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final int demoCapacity;

    WorkspaceCatalog(@Qualifier("physicalDataSource") DataSource physicalDataSource,
            @Value("${app.security.demo-capacity:0}") int demoCapacity) {
        this.physicalDataSource = physicalDataSource;
        this.jdbc = new JdbcTemplate(physicalDataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(physicalDataSource));
        this.demoCapacity = demoCapacity;
    }

    public List<String> schemas() {
        return jdbc.queryForList("select schema_name from public.workspace_catalog order by schema_name", String.class);
    }

    public List<String> activeEventSchemas() {
        return jdbc.queryForList("""
                select w.schema_name from public.workspace_catalog w
                join information_schema.schemata s on s.schema_name=w.schema_name
                where w.expires_at is null or w.expires_at > current_timestamp order by w.schema_name
                """, String.class);
    }

    public DemoWorkspace createDemo(String attempt) {
        if (demoCapacity <= 0) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Demo workspaces are disabled.");
        }
        String schema = "demo_" + (attempt == null ? UUID.randomUUID().toString().replace("-", "") : attemptHash(attempt));
        return transaction.execute(status -> {
            if (jdbc.queryForList("""
                    select schema_name from public.workspace_catalog
                    where schema_name = 'public' for update skip locked
                    """, String.class).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Demo setup is busy. Try again shortly.");
            }
            var existing = jdbc.query("""
                    select expires_at from public.workspace_catalog where schema_name = ?
                    """, (row, index) -> row.getObject(1, OffsetDateTime.class), schema);
            if (!existing.isEmpty()) {
                OffsetDateTime expiry = existing.getFirst();
                if (expiry == null || !expiry.isAfter(OffsetDateTime.now(ZoneOffset.UTC))) {
                    throw new ResponseStatusException(HttpStatus.GONE, "Demo attempt expired.");
                }
                return new DemoWorkspace(schema, expiry);
            }
            var retained = jdbc.queryForList("""
                    select schema_name from information_schema.schemata where schema_name like 'demo%'
                    """, String.class).stream().filter(WorkspaceContext::isDemoSchema).toList();
            if (retained.size() >= demoCapacity && !retained.contains(schema)) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Demo workspace capacity reached.");
            }
            migrate(schema);
            OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusHours(2);
            jdbc.update("insert into public.workspace_catalog (schema_name, expires_at) values (?, ?)", schema, expiresAt);
            return new DemoWorkspace(schema, expiresAt);
        });
    }

    private static String attemptHash(String attempt) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(attempt.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    void registerTraining() {
        transaction.executeWithoutResult(status -> {
            jdbc.queryForObject("select schema_name from public.workspace_catalog where schema_name='public' for update", String.class);
            jdbc.update("""
                    insert into public.workspace_catalog (schema_name)
                    select ? where not exists (select 1 from public.workspace_catalog where schema_name = ?)
                    """, WorkspaceContext.TRAINING, WorkspaceContext.TRAINING);
        });
    }

    void migrate(String schema) {
        Flyway.configure().dataSource(physicalDataSource).defaultSchema(schema).schemas(schema).load().migrate();
    }

    public record DemoWorkspace(String schema, OffsetDateTime expiresAt) {}
}
