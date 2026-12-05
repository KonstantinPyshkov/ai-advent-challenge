package ru.pyshkov.huginn.core;

import java.util.function.Consumer;

public interface AgentRuntime {

    AgentTurnResult run(AgentSession session, String userMessage, Consumer<AgentEvent> events);

    /**
     * Выполняет ход с дополнительным системным блоком (например, RAG-контекстом).
     *
     * <p>По умолчанию блок игнорируется, чтобы старые реализации и вызовы
     * работали без изменений.</p>
     *
     * @param extraSystemBlock дополнительный системный блок; {@code null} или
     *                         пустая строка — поведение как у обычного хода
     * @param events           приёмник событий
     * @return результат хода
     */
    default AgentTurnResult run(AgentSession session, String userMessage,
                                String extraSystemBlock, Consumer<AgentEvent> events) {
        return run(session, userMessage, events);
    }
}
