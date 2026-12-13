package ru.pyshkov.huginn.core;

import java.util.List;

public record ChatResult(
        String content,
        List<ToolCall> toolCalls,
        String finishReason,
        Usage usage,
        ModelMetrics metrics
) {
    public ChatResult {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    /** Прежняя сигнатура: метрики не заданы. */
    public ChatResult(String content, List<ToolCall> toolCalls, String finishReason, Usage usage) {
        this(content, toolCalls, finishReason, usage, null);
    }
}
