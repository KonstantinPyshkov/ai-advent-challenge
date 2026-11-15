package ru.pyshkov.huginn.core;

public record Usage(
        Integer promptTokens,
        Integer completionTokens,
        Integer cachedTokens,
        Long durationMs
) {
    public Integer totalTokens() {
        return promptTokens == null || completionTokens == null
                ? null
                : promptTokens + completionTokens;
    }

    public Double tokensPerSecond() {
        if (completionTokens == null || durationMs == null || durationMs <= 0) {
            return null;
        }
        return completionTokens * 1000.0 / durationMs;
    }
}
