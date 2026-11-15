package ru.pyshkov.huginn.core;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record AgentSession(
        String id,
        String title,
        Mode mode,
        String modelId,
        String strategy,
        List<AgentMessage> messages,
        Map<String, String> facts,
        String summary,
        int summaryThrough,
        AgentLimits limits,
        Instant createdAt,
        Instant updatedAt
) {
    public AgentSession {
        messages = messages == null ? List.of() : List.copyOf(messages);
        facts = facts == null ? Map.of() : Map.copyOf(facts);
    }
}
