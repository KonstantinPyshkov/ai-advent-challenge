package ru.pyshkov.huginn.agent.rag;

/**
 * Точный вопрос проверки поиска: ответ лежит в чанке с известной фразой-якорем.
 *
 * <p>В отличие от {@link RagEvalQuestion} здесь нет {@code chunkId}: нужный чанк
 * находится по {@code anchor} в каждой стратегии нарезки. Остальные поля
 * описывают вопрос и ожидаемый ответ человеческим языком.</p>
 *
 * @param id       стабильный идентификатор вопроса
 * @param question текст вопроса
 * @param source   исходный документ, в котором лежит ответ
 * @param anchor   фраза-якорь, по которой находится чанк; не короче 8 символов
 * @param expected ожидаемый ответ человеческим языком
 */
public record RagExactQuestion(String id,
                               String question,
                               String source,
                               String anchor,
                               String expected) {
}
