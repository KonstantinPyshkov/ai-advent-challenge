package ru.pyshkov.huginn.core;

/**
 * Метрики генерации модели. Нулевое значение означает «неизвестно»:
 * Ollama отдаёт их в финальном чанке NDJSON в наносекундах, здесь — миллисекунды.
 */
public record ModelMetrics(
        long loadMs,
        long promptEvalMs,
        long evalMs,
        long totalMs,
        long firstTokenMs,
        int promptEvalCount,
        int evalCount,
        int numCtx,
        String model,
        String keepAlive,
        long modelSizeBytes
) {
    /** Метрики без данных: например, для провайдера, который их не сообщает. */
    public static final ModelMetrics EMPTY =
            new ModelMetrics(0, 0, 0, 0, 0, 0, 0, 0, null, null, 0);
}
