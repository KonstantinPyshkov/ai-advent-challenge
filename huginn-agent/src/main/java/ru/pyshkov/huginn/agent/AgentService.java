package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentRuntime;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.AgentTurnResult;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.agent.runtime.FactsService;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.agent.runtime.ProfileService;
import ru.pyshkov.huginn.agent.runtime.SummaryService;
import ru.pyshkov.huginn.core.ModelPort;

import java.util.function.Consumer;

public final class AgentService {

    private final ConversationStore store;
    private final AgentRuntime runtime;
    private final ModelPort model;
    private final SummaryService summaries;
    private final FactsService facts;
    private final MemoryService memory;
    private final ProfileService profiles;

    public AgentService(ConversationStore store, AgentRuntime runtime, ModelPort model,
                        SummaryService summaries, FactsService facts,
                        MemoryService memory, ProfileService profiles) {
        this.store = store;
        this.runtime = runtime;
        this.model = model;
        this.summaries = summaries;
        this.facts = facts;
        this.memory = memory;
        this.profiles = profiles;
    }

    public AgentTurnResult send(String sessionId, String content, Consumer<AgentEvent> events) {
        return send(sessionId, content, null, events);
    }

    /**
     * Выполняет ход с дополнительным системным блоком (RAG-контекстом).
     *
     * <p>Блок передаётся только в собираемый контекст шага и не сохраняется
     * в сообщения сессии.</p>
     */
    public AgentTurnResult send(String sessionId, String content, String ragBlock,
                                Consumer<AgentEvent> events) {
        AgentSession session = store.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Сессия не найдена: " + sessionId));
        if (session.mode() != model.descriptor().mode()
                || !session.modelId().equals(model.descriptor().id())) {
            throw new IllegalStateException(
                    "Сессия создана с моделью " + session.modelId()
                            + " (" + session.mode() + "). Текущая модель: "
                            + model.descriptor().id() + " (" + model.descriptor().mode() + ").");
        }
        if (session.messages().isEmpty() && "Новый чат".equals(session.title())) {
            session = new AgentSession(
                    session.id(), titleFrom(content), session.mode(), session.modelId(),
                    session.strategy(), session.messages(), session.facts(), session.summary(),
                    session.summaryThrough(), session.limits(), session.createdAt(), session.updatedAt());
        }
        profiles.observe(content);
        FactsService.FactsUpdate extracted = facts.update(session, content, events);
        session = extracted.session();
        if ("memory".equals(session.strategy())) {
            memory.applyExtracted(session.id(), extracted.extracted(),
                    extracted.recordedAt(), events);
        }
        AgentTurnResult result = runtime.run(session, content, ragBlock, events);
        AgentSession updated = summaries.update(result.session(), events);
        store.save(updated);
        return new AgentTurnResult(updated, result.content(), result.usage());
    }

    private static String titleFrom(String content) {
        String value = content == null ? "" : content.replaceAll("\\s+", " ").strip();
        if (value.isBlank()) {
            return "Новый чат";
        }
        return value.length() <= 60 ? value : value.substring(0, 60) + "…";
    }
}
