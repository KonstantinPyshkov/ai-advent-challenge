package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.core.AgentTurnResult;

/**
 * Результат RAG-хода: обычный результат агента и разобранное evidence.
 *
 * @param turn   сохранённая сессия, очищенный ответ и расход токенов
 * @param answer источники, цитаты и итоги сверки
 */
public record RagTurnResult(AgentTurnResult turn, RagAnswer answer) {

    public RagTurnResult {
        if (turn == null) {
            throw new IllegalArgumentException("Результат хода обязателен");
        }
        if (answer == null) {
            throw new IllegalArgumentException("Разобранный RAG-ответ обязателен");
        }
    }
}
