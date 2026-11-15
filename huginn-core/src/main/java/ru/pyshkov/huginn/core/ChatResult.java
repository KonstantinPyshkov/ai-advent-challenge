package ru.pyshkov.huginn.core;

import java.util.List;

public record ChatResult(
        String content,
        List<ToolCall> toolCalls,
        String finishReason,
        Usage usage
) {
    public ChatResult {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }
}
