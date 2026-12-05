package ru.pyshkov.huginn.agent.index;

import java.util.List;

/** Хранилище локального индекса: чанки, векторы и метаданные стратегии. */
public interface DocumentIndexStore {

    /**
     * Метаданные сохранённой стратегии.
     *
     * @param model     модель эмбеддингов
     * @param dim       размерность вектора
     * @param chunks    число чанков
     * @param chars     суммарное число знаков
     * @param createdAt момент сохранения в ISO-8601
     */
    record StrategyMeta(String model, int dim, int chunks, int chars, String createdAt) {
    }

    /**
     * Полностью заменяет индекс одной стратегии в одной транзакции.
     *
     * @param strategy имя стратегии
     * @param chunks   чанки стратегии
     * @param vectors  векторы в порядке чанков
     * @param model    модель эмбеддингов
     * @param dim      размерность вектора
     */
    void replaceStrategy(String strategy, List<IndexedChunk> chunks, List<float[]> vectors,
                         String model, int dim);

    /** Читает чанки стратегии в порядке документов и порядковых номеров. */
    List<IndexedChunk> readChunks(String strategy);

    /** Читает векторы стратегии в том же порядке, что и {@link #readChunks(String)}. */
    List<float[]> readVectors(String strategy);

    /** Возвращает метаданные стратегии или {@code null}, если стратегия не сохранена. */
    StrategyMeta meta(String strategy);

    /** Проверяет, сохранена ли стратегия. */
    boolean hasStrategy(String strategy);
}
