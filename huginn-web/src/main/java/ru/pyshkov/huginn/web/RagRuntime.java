package ru.pyshkov.huginn.web;

import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.rag.RagEvaluation;
import ru.pyshkov.huginn.agent.rag.RagSearchComparison;
import ru.pyshkov.huginn.agent.rag.RagSearchPipeline;
import ru.pyshkov.huginn.agent.rag.RagService;
import ru.pyshkov.huginn.agent.rag.VectorIndexPort;

/**
 * Держит собранный RAG: конфиг, поиск, двухэтапный поиск, сравнение, прогон
 * проверки и статус.
 *
 * <p>Любая часть может отсутствовать: без конфига или с выключенным RAG
 * {@link #service()}, {@link #evaluation()}, {@link #pipeline()} и
 * {@link #comparison()} возвращают {@code null}, а без SQLite-индекса
 * отсутствуют прогон проверки, двухэтапный поиск и сравнение. Сетевых вызовов
 * конструктор не делает, поэтому приложение стартует без Qdrant, Ollama и
 * DeepSeek.</p>
 */
public final class RagRuntime {

    private final RagConfig config;
    private final RagService service;
    private final RagEvaluation evaluation;
    private final RagSearchPipeline pipeline;
    private final RagSearchComparison comparison;
    private final DocumentIndexStore indexStore;
    private final RagStatusService statusService;

    /**
     * Создаёт runtime.
     *
     * @param config     конфигурация RAG
     * @param service    поиск или {@code null}
     * @param evaluation прогон проверки или {@code null}
     * @param pipeline   двухэтапный поиск или {@code null}
     * @param comparison сравнение режимов поиска или {@code null}
     * @param indexStore локальный индекс или {@code null}
     * @param index      векторный индекс для статуса
     */
    public RagRuntime(RagConfig config, RagService service, RagEvaluation evaluation,
                      RagSearchPipeline pipeline, RagSearchComparison comparison,
                      DocumentIndexStore indexStore, VectorIndexPort index) {
        if (config == null) {
            throw new IllegalArgumentException("Конфигурация RAG обязательна");
        }
        if (index == null) {
            throw new IllegalArgumentException("Векторный индекс обязателен");
        }
        this.config = config;
        this.service = config.usable() ? service : null;
        this.evaluation = config.usable() ? evaluation : null;
        this.pipeline = config.usable() ? pipeline : null;
        this.comparison = config.usable() ? comparison : null;
        this.indexStore = indexStore;
        this.statusService = new RagStatusService(config, index, indexStore);
    }

    /** Конфигурация RAG, всегда не {@code null}. */
    public RagConfig config() {
        return config;
    }

    /** Поиск или {@code null}, если RAG выключен или конфиг битый. */
    public RagService service() {
        return service;
    }

    /** Прогон проверки или {@code null}, если нет индекса или конфига. */
    public RagEvaluation evaluation() {
        return evaluation;
    }

    /** Двухэтапный поиск (вектор, порог, лексика, переформулировка) или {@code null}. */
    public RagSearchPipeline pipeline() {
        return pipeline;
    }

    /** Сравнение четырёх режимов на двух нарезках или {@code null}. */
    public RagSearchComparison comparison() {
        return comparison;
    }

    /** Локальный индекс или {@code null}. */
    public DocumentIndexStore indexStore() {
        return indexStore;
    }

    /** Статус на момент вызова; проверки идут по сети, но не на старте. */
    public RagStatusService.Status status() {
        return statusService.status();
    }

    /** Сервис статуса. */
    public RagStatusService statusService() {
        return statusService;
    }
}
