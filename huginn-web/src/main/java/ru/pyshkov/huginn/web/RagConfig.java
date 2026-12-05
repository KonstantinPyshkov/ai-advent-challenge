package ru.pyshkov.huginn.web;

/**
 * Конфигурация RAG из {@code config/rag.json}.
 *
 * <p>{@code problem} заполняется загрузчиком, если файл отсутствует, не читается
 * или не проходит валидацию. Такой конфиг не роняет приложение: RAG просто
 * выключен, а причина видна в статусе. Поле не является частью JSON-файла.</p>
 *
 * @param version         версия формата
 * @param enabled         включён ли RAG
 * @param qdrantUrl       адрес Qdrant
 * @param ollamaUrl       адрес Ollama
 * @param embeddingModel  модель эмбеддингов
 * @param strategy        стратегия нарезки по умолчанию
 * @param collection      основная коллекция Qdrant
 * @param fixedCollection коллекция fixed-нарезки для проверки
 * @param topK            число фрагментов, 1..20
 * @param indexDb         путь к SQLite-индексу
 * @param evalQuestions   путь к вопросам RAG-проверки
 * @param evalResults     путь к последнему отчёту RAG-проверки
 * @param problem         причина недоступности конфига или {@code null}
 */
public record RagConfig(int version,
                        boolean enabled,
                        String qdrantUrl,
                        String ollamaUrl,
                        String embeddingModel,
                        String strategy,
                        String collection,
                        String fixedCollection,
                        int topK,
                        String indexDb,
                        String evalQuestions,
                        String evalResults,
                        String problem) {

    /** Коллекция и topK по умолчанию нужны, чтобы клиенты создавались без сети. */
    public static final String DEFAULT_QDRANT_URL = "http://127.0.0.1:6333";
    public static final String DEFAULT_OLLAMA_URL = "http://127.0.0.1:11434";
    public static final String DEFAULT_EMBEDDING_MODEL = "bge-m3";
    public static final String DEFAULT_STRATEGY = "structural";
    public static final String DEFAULT_COLLECTION = "huginn_structural";
    public static final String DEFAULT_FIXED_COLLECTION = "huginn_fixed";
    public static final int DEFAULT_TOP_K = 5;
    public static final String DEFAULT_INDEX_DB = "data/day22-index.db";
    public static final String DEFAULT_EVAL_QUESTIONS = "config/rag-eval.json";
    public static final String DEFAULT_EVAL_RESULTS = "data/day22-rag-eval.json";

    /** Конфиг, прочитанный и проверенный без ошибок. */
    public boolean configured() {
        return problem == null;
    }

    /** RAG можно использовать: конфиг корректен и включён. */
    public boolean usable() {
        return problem == null && enabled;
    }

    /** Причина, по которой RAG выключен, или {@code null}. */
    public String disabledReason() {
        if (problem != null) {
            return problem;
        }
        return enabled ? null : "RAG выключен в config/rag.json";
    }

    /**
     * Безопасный конфиг-заглушка: приложение стартует, RAG выключен.
     *
     * @param reason понятная причина недоступности
     */
    public static RagConfig disabled(String reason) {
        return new RagConfig(1, false, DEFAULT_QDRANT_URL, DEFAULT_OLLAMA_URL,
                DEFAULT_EMBEDDING_MODEL, DEFAULT_STRATEGY, DEFAULT_COLLECTION,
                DEFAULT_FIXED_COLLECTION, DEFAULT_TOP_K, DEFAULT_INDEX_DB,
                DEFAULT_EVAL_QUESTIONS, DEFAULT_EVAL_RESULTS,
                reason == null || reason.isBlank() ? "RAG выключен" : reason);
    }
}
