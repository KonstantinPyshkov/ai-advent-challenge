package ru.pyshkov.huginn.agent.rag;

import java.util.List;

/**
 * Контрольный вопрос RAG-проверки.
 *
 * @param id       стабильный идентификатор вопроса
 * @param question текст вопроса
 * @param source   исходный документ, в котором лежит ответ
 * @param chunkId  id чанка, в котором лежат якорь и факты
 * @param anchor   фраза-якорь, по которой проверяется попадание чанка в выдачу
 * @param expected ожидаемый ответ человеческим языком
 * @param facts    группы альтернатив: в ответе должна встретиться хотя бы одна
 *                 альтернатива каждой группы
 */
public record RagEvalQuestion(String id,
                              String question,
                              String source,
                              String chunkId,
                              String anchor,
                              String expected,
                              List<List<String>> facts) {

    public RagEvalQuestion {
        facts = facts == null ? List.of() : facts.stream()
                .map(group -> group == null ? List.<String>of() : List.copyOf(group))
                .toList();
    }
}
