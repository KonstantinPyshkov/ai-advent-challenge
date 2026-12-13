package ru.pyshkov.huginn.agent.rag.bench;

/**
 * Шаблон промпта Дня 29: человекочитаемое имя и инструкция для модели.
 *
 * <p>Фраза отказа уже подставлена загрузчиком конфигурации: плейсхолдер
 * {@code {{refusal}}} заменяется на
 * {@link ru.pyshkov.huginn.agent.rag.RagPromptBuilder#CITATIONS_REFUSAL}.</p>
 *
 * @param id           идентификатор шаблона, например {@code t1}
 * @param name         название для отчёта
 * @param instructions полная инструкция промпта
 */
public record Day29Template(String id, String name, String instructions) {
    public Day29Template {
        id = id == null ? "" : id.strip();
        name = name == null ? "" : name.strip();
        instructions = instructions == null ? "" : instructions.strip();
    }
}
