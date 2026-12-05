package ru.pyshkov.huginn.web;

import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.rag.RagEvaluation;
import ru.pyshkov.huginn.agent.rag.RagService;
import ru.pyshkov.huginn.agent.rag.VectorIndexPort;

/**
 * Держит собранный RAG: конфиг, поиск, прогон проверки и статус.
 *
 * <p>Любая часть может отсутствовать: без конфига или с выключенным RAG
 * {@link #service()} и {@link #evaluation()} возвращают {@code null}, а без
 * SQLite-индекса отсутствует только прогон проверки. Сетевых вызовов
 * конструктор не делает, поэтому приложение стартует без Qdrant, Ollama и
 * DeepSeek.</p>
 */
public final class RagRuntime {

    private final RagConfig config;
    private final RagService service;
    private final RagEvaluation evaluation;
    private final DocumentIndexStore indexStore;
    private final RagStatusService statusService;

    /**
     * Создаёт runtime.
     *
     * @param config    конфигурация RAG
     * @param service   поиск или {@code null}
     * @param evaluation прогон проверки или {@code null}
     * @param indexStore локальный индекс или {@code null}
     * @param index     векторный индекс для статуса
     */
    public RagRuntime(RagConfig config, RagService service, RagEvaluation evaluation,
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
