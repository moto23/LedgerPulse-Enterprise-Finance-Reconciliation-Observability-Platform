package com.portfolio.billingreconciliation.service;

public final class OperatorContext {
    private static final String SYSTEM_ACTOR = "system";
    private static final ThreadLocal<String> ACTOR = ThreadLocal.withInitial(() -> SYSTEM_ACTOR);

    private OperatorContext() {
    }

    public static String actor() {
        return ACTOR.get();
    }

    public static void setActor(String actor) {
        if (actor == null || actor.isBlank()) {
            ACTOR.set(SYSTEM_ACTOR);
            return;
        }
        String normalized = actor.trim();
        ACTOR.set(normalized.length() > 64 ? normalized.substring(0, 64) : normalized);
    }

    public static void clear() {
        ACTOR.remove();
    }
}
