package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentRuntime;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.AgentTurnResult;
import ru.pyshkov.huginn.core.ConversationStore;

import java.util.function.Consumer;

public final class AgentService {

    private final ConversationStore store;
    private final AgentRuntime runtime;

    public AgentService(ConversationStore store, AgentRuntime runtime) {
        this.store = store;
        this.runtime = runtime;
    }

    public AgentTurnResult send(String sessionId, String content, Consumer<AgentEvent> events) {
        AgentSession session = store.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Сессия не найдена: " + sessionId));
        if (session.messages().isEmpty() && "Новый чат".equals(session.title())) {
            session = new AgentSession(
                    session.id(), titleFrom(content), session.mode(), session.modelId(),
                    session.strategy(), session.messages(), session.facts(), session.summary(),
                    session.limits(), session.createdAt(), session.updatedAt());
        }
        AgentTurnResult result = runtime.run(session, content, events);
        store.save(result.session());
        return result;
    }

    private static String titleFrom(String content) {
        String value = content == null ? "" : content.replaceAll("\\s+", " ").strip();
        if (value.isBlank()) {
            return "Новый чат";
        }
        return value.length() <= 60 ? value : value.substring(0, 60) + "…";
    }
}
