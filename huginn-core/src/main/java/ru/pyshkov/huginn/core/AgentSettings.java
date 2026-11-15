package ru.pyshkov.huginn.core;

import java.time.Duration;

public record AgentSettings(
        int maxSteps,
        int maxToolCalls,
        Duration toolTimeout,
        Duration requestTimeout,
        double temperature,
        int maxOutputTokens,
        int windowSize
) {
    public static AgentSettings defaults() {
        return new AgentSettings(
                8, 8, Duration.ofSeconds(10), Duration.ofSeconds(120),
                0.2, 4096, 8
        );
    }
}
