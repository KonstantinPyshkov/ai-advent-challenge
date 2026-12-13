package ru.pyshkov.huginn.agent.hybrid;

/**
 * Запрос прогона Дня 30.
 *
 * <p>{@code question} — короткая формулировка для отчёта и истории, {@code text}
 * — то, что реально уходит в чат. Для длинного контекста {@code text} содержит
 * весь документ и вопрос в конце; для остальных запросов совпадает с
 * {@code question}.</p>
 *
 * @param id       стабильный идентификатор запроса
 * @param category категория: {@code simple}, {@code private}, {@code complex},
 *                 {@code long} или {@code strict}
 * @param question короткая формулировка
 * @param text     полный текст сообщения пользователя
 * @param expect   ожидания от ответа
 */
public record HybridQuery(
        String id,
        String category,
        String question,
        String text,
        HybridExpect expect
) {

    public HybridQuery {
        id = id == null ? "" : id.strip();
        category = category == null ? "" : category.strip();
        question = question == null ? "" : question.strip();
        text = text == null || text.isBlank() ? question : text;
        expect = expect == null ? HybridExpect.any() : expect;
        if (id.isEmpty()) {
            throw new IllegalArgumentException("Идентификатор запроса Дня 30 обязателен");
        }
        if (category.isEmpty()) {
            throw new IllegalArgumentException("Категория запроса " + id + " обязательна");
        }
    }

    public boolean isLong() {
        return "long".equals(category);
    }
}
