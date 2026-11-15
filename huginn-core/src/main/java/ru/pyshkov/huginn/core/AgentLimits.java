package ru.pyshkov.huginn.core;

import java.time.Duration;

public record AgentLimits(
        int maxSteps,
        int maxToolCalls,
        Duration toolTimeout,
        Duration requestTimeout,
        Integer contextLimit
) {
    public static AgentLimits defaults() {
        return new AgentLimits(8, 8, Duration.ofSeconds(10), Duration.ofSeconds(120), 8192);
    }
}
