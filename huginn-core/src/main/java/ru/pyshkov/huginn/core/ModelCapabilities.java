package ru.pyshkov.huginn.core;

public record ModelCapabilities(
        boolean tools,
        boolean streaming,
        boolean usage,
        boolean cacheMetrics,
        boolean pricing,
        boolean thinking
) {
}
