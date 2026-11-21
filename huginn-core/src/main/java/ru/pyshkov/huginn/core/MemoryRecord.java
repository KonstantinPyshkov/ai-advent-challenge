package ru.pyshkov.huginn.core;

import java.time.Instant;

public record MemoryRecord(
        String id,
        MemoryLayer layer,
        String scopeId,
        String key,
        MemoryKind kind,
        String value,
        String source,
        Instant recordedAt,
        Instant createdAt,
        Instant updatedAt
) {
}
