package ru.pyshkov.huginn.core;

import java.time.Instant;

/**
 * Запись журнала памяти: что произошло с фактом, что было и что стало.
 * {@code sessionId} — чат, из которого пришло изменение, даже если факт
 * лежит в общем long-term scope.
 */
public record MemoryChange(
        long id,
        MemoryLayer layer,
        String sessionId,
        String scopeId,
        String key,
        MemoryKind kind,
        MemoryAction action,
        String oldValue,
        String newValue,
        String source,
        Instant recordedAt,
        Instant changedAt,
        String reason
) {
}
