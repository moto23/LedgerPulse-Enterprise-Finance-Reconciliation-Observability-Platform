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
    private final boolean reclaimExpiredDemos;

    WorkspaceCatalog(@Qualifier("physicalDataSource") DataSource physicalDataSource,
            @Value("${app.security.demo-capacity:0}") int demoCapacity,
            @Value("${app.security.reclaim-expired-demos:false}") boolean reclaimExpiredDemos) {
        this.physicalDataSource = physicalDataSource;
        this.jdbc = new JdbcTemplate(physicalDataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(physicalDataSource));
        this.demoCapacity = demoCapacity;
        this.reclaimExpiredDemos = reclaimExpiredDemos;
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

    public boolean activeDemo(String schema) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from public.workspace_catalog w
                join information_schema.schemata s on s.schema_name=w.schema_name
                where w.schema_name=? and w.expires_at > current_timestamp)
                """, Boolean.class, schema));
    }

    public void provisionNamedWorkspace(String schema) {
        if (!WorkspaceContext.isNamedSchema(schema)) throw new IllegalArgumentException("Invalid named workspace");
        migrate(schema);
        jdbc.update("insert into public.workspace_catalog (schema_name) values (?)", schema);
    }

    public boolean namedWorkspaceAtCapacity(String schema) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select coalesce(sum(pg_total_relation_size(c.oid)),0) >= 33554432
                from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
                where n.nspname=? and c.relkind='r'
                """, Boolean.class, schema));
    }

    public DemoWorkspace createDemo(String attempt) {
        if (demoCapacity <= 0) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Demo workspaces are disabled.");
        }
        String schema = "demo_" + (attempt == null ? UUID.randomUUID().toString().replace("-", "") : attemptHash(attempt));
        if (reclaimExpiredDemos) reclaimExpiredDemo();
        return transaction.execute(status -> {
            if (!tryLockAdmission()) {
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

    private boolean tryLockAdmission() {
        return !jdbc.queryForList("""
                select schema_name from public.workspace_catalog
                where schema_name = 'public' for update skip locked
                """, String.class).isEmpty();
    }

    private void reclaimExpiredDemo() {
        try {
            transaction.executeWithoutResult(status -> {
                if (!tryLockAdmission()) return;
                // Protect requests already in flight at expiry and bound DDL waits on active transactions.
                jdbc.execute("set local lock_timeout = '250ms'");
                jdbc.execute("set local statement_timeout = '2s'");
                var expired = jdbc.queryForList("""
                        select schema_name from public.workspace_catalog
                        where expires_at <= current_timestamp - interval '5 minutes'
                        and schema_name ~ '^demo_[0-9a-f]{32}$'
                        order by expires_at, schema_name limit 1 for update skip locked
                        """, String.class);
                if (expired.isEmpty()) return;
                String schema = expired.getFirst();
                if (!WorkspaceContext.isDemoSchema(schema)) throw new IllegalStateException("Invalid expired demo schema");
                jdbc.execute("drop schema if exists " + schema + " cascade");
                jdbc.update("delete from public.workspace_catalog where schema_name = ?", schema);
            });
        } catch (org.springframework.dao.DataAccessException error) {
            if (!(error.getMostSpecificCause() instanceof java.sql.SQLException sql)
                    || !List.of("55P03", "57014").contains(sql.getSQLState())) throw error;
            // Keep the schema and catalog row. A later admission can try again.
        }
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
