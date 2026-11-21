package ru.pyshkov.huginn.core;

import java.time.Instant;

public record MemoryRecord(
        String id,
        MemoryLayer layer,
        String scopeId,
        String key,
        String value,
        String source,
        Instant createdAt,
        Instant updatedAt
) {
}
