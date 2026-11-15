package ru.pyshkov.huginn.core;

import java.time.Instant;

public record SessionSummary(
        String id,
        String title,
        Mode mode,
        String modelId,
        Instant updatedAt
) {
}
