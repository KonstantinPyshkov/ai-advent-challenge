package ru.pyshkov.huginn.core;

import java.time.Instant;

/**
 * Запись истории изменений политики: что, где, когда и почему изменилось.
 */
public record InvariantChange(
        Long id,
        String scope,
        String sessionId,
        String invariantId,
        String action,
        String oldJson,
        String newJson,
        String reason,
        Instant changedAt) {

    public static final String SCOPE_GLOBAL = "GLOBAL";
    public static final String SCOPE_SESSION = "SESSION";

    public static final String BASELINE = "BASELINE";
    public static final String ADD = "ADD";
    public static final String CHANGE = "CHANGE";
    public static final String DISABLE = "DISABLE";
    public static final String REMOVE = "REMOVE";

    public static InvariantChange of(String scope, String sessionId, String invariantId,
                                     String action, String oldJson, String newJson,
                                     String reason, Instant changedAt) {
        return new InvariantChange(null, scope, sessionId, invariantId, action,
                oldJson, newJson, reason, changedAt);
    }
}
