package ru.pyshkov.huginn.agent.rag;

import java.util.List;

/**
 * Конфигурация RAG-проверки.
 *
 * @param version   версия формата
 * @param topK      число фрагментов в промпте и в проверке поиска
 * @param questions ровно 10 контрольных вопросов
 */
public record RagEvalConfig(int version, int topK, List<RagEvalQuestion> questions) {

    public RagEvalConfig {
        questions = questions == null ? List.of() : List.copyOf(questions);
    }
}
