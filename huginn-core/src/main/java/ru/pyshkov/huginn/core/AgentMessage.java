package ru.pyshkov.huginn.core;

import java.time.Instant;
import java.util.List;

public record AgentMessage(
        String id,
        Role role,
        String content,
        List<ToolCall> toolCalls,
        String toolCallId,
        String toolName,
        Usage usage,
        Instant createdAt
) {
    public AgentMessage {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }
}
