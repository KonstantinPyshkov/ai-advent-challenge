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
        Instant createdAt,
        MessageStatus status
) {
    public AgentMessage {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    /** Обычное сообщение без статуса: прежний набор полей. */
    public AgentMessage(String id, Role role, String content, List<ToolCall> toolCalls,
                        String toolCallId, String toolName, Usage usage, Instant createdAt) {
        this(id, role, content, toolCalls, toolCallId, toolName, usage, createdAt, null);
    }
}
