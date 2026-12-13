package ru.pyshkov.huginn.core;

public record Usage(
        Integer promptTokens,
        Integer completionTokens,
        Integer cachedTokens,
        Long durationMs,
        ModelMetrics metrics
) {
    /** Прежняя сигнатура: метрики не заданы. */
    public Usage(Integer promptTokens, Integer completionTokens,
                 Integer cachedTokens, Long durationMs) {
        this(promptTokens, completionTokens, cachedTokens, durationMs, null);
    }

    public Integer totalTokens() {
        return promptTokens == null || completionTokens == null
                ? null
                : promptTokens + completionTokens;
    }

    public Double tokensPerSecond() {
        if (completionTokens == null) {
            return null;
        }
        if (metrics != null && metrics.evalMs() > 0) {
            return completionTokens / (metrics.evalMs() / 1000.0);
        }
        if (durationMs == null || durationMs <= 0) {
            return null;
        }
        return completionTokens * 1000.0 / durationMs;
    }
}
