package ru.pyshkov.huginn.core;

public record ModelDescriptor(
        String id,
        String provider,
        String label,
        Mode mode,
        ModelCapabilities capabilities,
        Integer contextLimit,
        Pricing pricing
) {
}
