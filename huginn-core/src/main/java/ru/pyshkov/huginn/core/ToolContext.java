package ru.pyshkov.huginn.core;

import java.time.Clock;

public record ToolContext(
        String sessionId,
        Clock clock,
        String lastUserMessage
) {
    public ToolContext(String sessionId, Clock clock) {
        this(sessionId, clock, "");
    }
}
