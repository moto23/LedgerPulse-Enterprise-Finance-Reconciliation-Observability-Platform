import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;

// Small JDBC companion for measure_recovery.py. Use only with its disposable configuration.
class RecoveryGate {
    public static void main(String[] args) throws Exception {
        String url = System.getenv("LEDGERPULSE_RECOVERY_JDBC_URL");
        if (url == null || !url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/ledgerpulse_recovery")) {
            throw new IllegalArgumentException("Use an isolated loopback database named ledgerpulse_recovery.");
        }
        var input = new BufferedReader(new InputStreamReader(System.in));
        try (var db = DriverManager.getConnection(url, "ledgerpulse_studio_smoke", "")) {
            String baseline = ledgerCounts(db);
            if (!baseline.startsWith("5,6,1,5,")) {
                throw new IllegalStateException("Load only the checked-in demo-small ledger into the recovery database.");
            }
            String ledgerHash = ledgerHash(db);
            db.setAutoCommit(false);
            try (var gate = db.createStatement()) {
                gate.execute("set local lock_timeout = '5s'");
                gate.execute("lock table public.investigation_cases in access exclusive mode");
                System.out.println("READY");
                long id = Long.parseLong(input.readLine());
                String owner = awaitBlockedWorker(db, id);
                if (count(db, "select count(*) from public.reconciliation_results where run_id=?", id) != 0) {
                    throw new IllegalStateException("Results became visible before commit.");
                }
                System.out.println("BLOCKED " + owner);
                if (!"UNLOCK".equals(input.readLine())) throw new IllegalStateException("Expected unlock.");
                db.rollback();
                if (!"VERIFY".equals(input.readLine())) throw new IllegalStateException("Expected verification.");
                if (!baseline.equals(ledgerCounts(db)) || !ledgerHash.equals(ledgerHash(db))
                        || count(db, "select count(*) from public.reconciliation_results where run_id=?", id) != 0
                        || count(db, """
                            select count(*) from public.audit_logs where entity_type='RECONCILIATION_RUN'
                            and entity_id=cast(? as varchar) and action='RECONCILIATION_FAILED'
                            """, id) != 1) {
                    throw new IllegalStateException("Partial/duplicate effects or missing terminal audit.");
                }
                System.out.println("VERIFIED " + baseline);
            } finally {
                db.rollback();
            }
        }
    }

    private static String awaitBlockedWorker(Connection db, long id) throws Exception {
        long until = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        try (var query = db.prepareStatement("""
                select application_name from pg_stat_activity
                where application_name in ('ledgerpulse-recovery-primary','ledgerpulse-recovery-standby')
                  and wait_event_type='Lock' and query ilike '%investigation_cases%'
                  and pg_backend_pid()=any(pg_blocking_pids(pid))
                  and exists (select 1 from public.reconciliation_runs where id=?
                    and status='STARTED' and execution_started_at is not null and progress_percent >= 70)
                """)) {
            query.setLong(1, id);
            while (System.nanoTime() < until) {
                try (var reset = db.createStatement()) { reset.execute("select pg_stat_clear_snapshot()"); }
                try (var rows = query.executeQuery()) {
                    if (rows.next()) return rows.getString(1);
                }
                Thread.sleep(50);
            }
        }
        throw new IllegalStateException("No worker blocked after result insertion.");
    }

    private static String ledgerCounts(Connection db) throws Exception {
        try (var sql = db.createStatement(); var row = sql.executeQuery("""
                select concat_ws(',', (select count(*) from public.orders), (select count(*) from public.payments),
                    (select count(*) from public.refunds), (select count(*) from public.provider_settlements),
                    (select count(*) from public.investigation_cases), (select count(*) from public.resolution_reversals),
                    (select count(*) from public.reconciliation_results))
                """)) {
            row.next();
            return row.getString(1);
        }
    }

    private static long count(Connection db, String sql, long id) throws Exception {
        try (var statement = db.prepareStatement(sql)) {
            statement.setLong(1, id);
            try (var row = statement.executeQuery()) { row.next(); return row.getLong(1); }
        }
    }

    private static String ledgerHash(Connection db) throws Exception {
        try (var sql = db.createStatement(); var row = sql.executeQuery("""
                select encode(sha256(convert_to(jsonb_build_array(
                  (select jsonb_agg(to_jsonb(o) order by id) from public.orders o),
                  (select jsonb_agg(to_jsonb(p) order by id) from public.payments p),
                  (select jsonb_agg(to_jsonb(r) order by id) from public.refunds r),
                  (select jsonb_agg(to_jsonb(s) order by id) from public.provider_settlements s)
                )::text, 'UTF8')), 'hex')
                """)) {
            row.next();
            return row.getString(1);
        }
    }
}
