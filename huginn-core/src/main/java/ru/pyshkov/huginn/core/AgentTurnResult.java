package ru.pyshkov.huginn.core;

public record AgentTurnResult(
        AgentSession session,
        String content,
        Usage usage
) {
}
