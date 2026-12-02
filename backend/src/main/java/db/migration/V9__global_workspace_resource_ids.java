package db.migration;

import java.sql.ResultSet;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V9__global_workspace_resource_ids extends BaseJavaMigration {
    private static final List<String> TABLES = List.of("import_jobs", "reconciliation_runs", "reconciliation_results");

    @Override
    public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        boolean postgres = connection.getMetaData().getDatabaseProductName().equals("PostgreSQL");
        String schema = connection.getSchema();
        try (var statement = connection.createStatement()) {
            if ("public".equals(schema)) {
                long highest = 0;
                for (String table : TABLES) {
                    try (ResultSet rows = statement.executeQuery("select coalesce(max(id), 0) from " + table)) {
                        rows.next();
                        highest = Math.max(highest, rows.getLong(1));
                    }
                }
                statement.execute("create sequence public.workspace_resource_ids start with " + Math.addExact(highest, 1));
            }
            String nextId = postgres ? "nextval('public.workspace_resource_ids')" : "next value for public.workspace_resource_ids";
            for (String table : TABLES) {
                if (!postgres) {
                    statement.execute("alter table " + table + " alter column id drop identity");
                }
                statement.execute("alter table " + table + " alter column id set default " + nextId);
            }
        }
    }
}
