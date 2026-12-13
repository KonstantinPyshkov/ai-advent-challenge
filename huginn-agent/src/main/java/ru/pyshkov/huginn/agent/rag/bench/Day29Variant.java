package ru.pyshkov.huginn.agent.rag.bench;

/**
 * Один вариант матрицы Дня 29: модель, квантование, окно контекста и шаблон.
 *
 * @param id           стабильный идентификатор, например {@code v1}
 * @param label        подпись для пользователя; результатов не содержит
 * @param model        имя локальной модели Ollama
 * @param quantization подпись квантования для отчёта
 * @param numCtx       окно контекста
 * @param template     идентификатор шаблона промпта
 */
public record Day29Variant(
        String id,
        String label,
        String model,
        String quantization,
        int numCtx,
        String template
) {
    public Day29Variant {
        id = id == null ? "" : id.strip();
        label = label == null ? "" : label.strip();
        model = model == null ? "" : model.strip();
        quantization = quantization == null ? "" : quantization.strip();
        template = template == null ? "" : template.strip();
    }
}
