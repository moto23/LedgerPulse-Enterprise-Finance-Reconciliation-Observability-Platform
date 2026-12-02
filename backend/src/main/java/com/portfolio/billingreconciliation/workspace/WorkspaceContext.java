package com.portfolio.billingreconciliation.workspace;

public final class WorkspaceContext {
    public static final String LEGACY = "public";
    public static final String TRAINING = "synthetic_training";
    private static final ThreadLocal<String> SCHEMA = new ThreadLocal<>();

    private WorkspaceContext() {}

    public static String schema() {
        String name = SCHEMA.get();
        return name == null ? LEGACY : name;
    }

    public static Scope open(String schema) {
        if (!LEGACY.equals(schema) && !TRAINING.equals(schema) && !isDemoSchema(schema) && !isNamedSchema(schema)) {
            throw new IllegalArgumentException("Invalid workspace");
        }
        String previous = SCHEMA.get();
        SCHEMA.set(schema);
        return () -> {
            if (previous == null) {
                SCHEMA.remove();
            } else {
                SCHEMA.set(previous);
            }
        };
    }

    static boolean isDemoSchema(String schema) {
        return schema.matches("demo_[0-9a-f]{32}");
    }

    public static boolean isNamedSchema(String schema) {
        return schema.matches("acct_[0-9a-f]{32}");
    }

    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
