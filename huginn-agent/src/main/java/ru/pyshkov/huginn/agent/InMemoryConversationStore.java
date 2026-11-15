package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.SessionSummary;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryConversationStore implements ConversationStore {

    private final Map<String, AgentSession> sessions = new ConcurrentHashMap<>();

    @Override
    public AgentSession create(AgentSession session) {
        sessions.put(session.id(), session);
        return session;
    }

    @Override
    public Optional<AgentSession> find(String sessionId) {
        return Optional.ofNullable(sessions.get(sessionId));
    }

    @Override
    public List<SessionSummary> list() {
        return sessions.values().stream()
                .sorted(Comparator.comparing(AgentSession::updatedAt).reversed())
                .map(s -> new SessionSummary(s.id(), s.title(), s.mode(), s.modelId(), s.updatedAt()))
                .toList();
    }

    @Override
    public void save(AgentSession session) {
        sessions.put(session.id(), session);
    }

    @Override
    public void delete(String sessionId) {
        sessions.remove(sessionId);
    }
}
