package ru.pyshkov.huginn.agent.rag.control;

import java.util.List;

/**
 * Контрольный вопрос Дня 28.
 *
 * @param id              стабильный идентификатор
 * @param question        текст вопроса
 * @param source          ожидаемый источник
 * @param anchor          якорная фраза для поиска чанка
 * @param expected        ожидаемый ответ для отчёта
 * @param facts           группы альтернатив; каждая группа должна встретиться
 * @param chunkId         необязательный идентификатор чанка из старого набора
 * @param resolvedChunkId чанк, найденный по chunkId или anchor
 * @param category        {@code book}/{@code config}/{@code code}/{@code other}
 */
public record RagControlQuestion(
        String id,
        String question,
        String source,
        String anchor,
        String expected,
        List<List<String>> facts,
        String chunkId,
        String resolvedChunkId,
        String category
) {
    public RagControlQuestion {
        facts = facts == null ? List.of() : facts.stream().map(List::copyOf).toList();
    }
}
