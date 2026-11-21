package ru.pyshkov.huginn.core;

import java.time.Instant;

public record UserProfile(
        String id,
        String name,
        String style,
        String format,
        String tone,
        String constraints,
        String preferences,
        boolean autoUpdate,
        boolean active,
        Instant createdAt,
        Instant updatedAt
) {
}
