import java.sql.DriverManager;
import java.util.UUID;

// For the browser smoke only. The runner must provision a disposable local cluster
// with this dedicated role and port before enabling fixture mutation.
class IsolatedEvidenceFixture {
    public static void main(String[] arguments) throws Exception {
        String schema = arguments[0];
        if (!schema.matches("demo_[a-f0-9]{32}")) {
            throw new IllegalArgumentException("Expected a generated demo schema");
        }
        UUID caseId = UUID.fromString(arguments[1]);
        try (var connection = DriverManager.getConnection(
                "jdbc:postgresql://127.0.0.1:55440/postgres", "ledgerpulse_studio_smoke", "");
             var statement = connection.prepareStatement(
                "update " + schema + ".investigation_cases set evidence = '[]' where id = ?")) {
            statement.setObject(1, caseId);
            if (statement.executeUpdate() != 1) {
                throw new IllegalStateException("Missing disposable case");
            }
        }
    }
}
