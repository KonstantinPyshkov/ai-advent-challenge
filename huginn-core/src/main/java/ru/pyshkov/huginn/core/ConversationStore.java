package ru.pyshkov.huginn.core;

import java.util.List;
import java.util.Optional;

public interface ConversationStore {
    AgentSession create(AgentSession session);
    Optional<AgentSession> find(String sessionId);
    List<SessionSummary> list();
    void save(AgentSession session);
    void delete(String sessionId);
}
