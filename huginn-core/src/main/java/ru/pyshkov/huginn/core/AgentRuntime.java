package ru.pyshkov.huginn.core;

import java.util.function.Consumer;

public interface AgentRuntime {
    AgentTurnResult run(AgentSession session, String userMessage, Consumer<AgentEvent> events);
}
