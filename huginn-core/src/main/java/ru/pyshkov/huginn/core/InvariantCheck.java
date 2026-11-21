package ru.pyshkov.huginn.core;

import java.time.Instant;

/**
 * Факт блокировки ответа. Пишется только при нарушении инварианта.
 */
public record InvariantCheck(
        Long id,
        String sessionId,
        String invariantId,
        String scope,
        Instant checkedAt,
        String reason,
        String answerExcerpt) {

    public static InvariantCheck of(String sessionId, String invariantId, String scope,
                                    Instant checkedAt, String reason, String answerExcerpt) {
        return new InvariantCheck(null, sessionId, invariantId, scope,
                checkedAt, reason, answerExcerpt);
    }
}
