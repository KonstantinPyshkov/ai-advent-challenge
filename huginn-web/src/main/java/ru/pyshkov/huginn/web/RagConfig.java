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
 * @param retrieveTopK    кандидатов до фильтрации, 5..50
 * @param scoreThreshold  порог косинусной близости, 0..1
 * @param rrfK            константа сглаживания RRF, 10..1000
 * @param vectorWeight    вес векторного списка в RRF
 * @param lexicalWeight   вес лексического списка в RRF
 * @param rewriteTimeoutSeconds таймаут переформулировки, 1..60
 * @param rewriteMaxTokens лимит токенов переформулировки, 16..256
 * @param indexDb         путь к SQLite-индексу
 * @param evalQuestions   путь к вопросам RAG-проверки
 * @param evalResults     путь к последнему отчёту RAG-проверки
 * @param exactQuestions  путь к точным вопросам сравнения поиска
 * @param compareResults  путь к отчёту сравнения поиска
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
                        int retrieveTopK,
                        double scoreThreshold,
                        int rrfK,
                        double vectorWeight,
                        double lexicalWeight,
                        int rewriteTimeoutSeconds,
                        int rewriteMaxTokens,
                        String indexDb,
                        String evalQuestions,
                        String evalResults,
                        String exactQuestions,
                        String compareResults,
                        String problem) {

    /** Коллекция и topK по умолчанию нужны, чтобы клиенты создавались без сети. */
    public static final String DEFAULT_QDRANT_URL = "http://127.0.0.1:6333";
    public static final String DEFAULT_OLLAMA_URL = "http://127.0.0.1:11434";
    public static final String DEFAULT_EMBEDDING_MODEL = "bge-m3";
    public static final String DEFAULT_STRATEGY = "structural";
    public static final String DEFAULT_COLLECTION = "huginn_structural";
    public static final String DEFAULT_FIXED_COLLECTION = "huginn_fixed";
    public static final int DEFAULT_TOP_K = 5;
    public static final int DEFAULT_RETRIEVE_TOP_K = 20;
    public static final double DEFAULT_SCORE_THRESHOLD = 0.45;
    public static final int DEFAULT_RRF_K = 60;
    public static final double DEFAULT_VECTOR_WEIGHT = 1.0;
    public static final double DEFAULT_LEXICAL_WEIGHT = 1.0;
    public static final int DEFAULT_REWRITE_TIMEOUT_SECONDS = 10;
    public static final int DEFAULT_REWRITE_MAX_TOKENS = 60;
    public static final String DEFAULT_INDEX_DB = "data/day22-index.db";
    public static final String DEFAULT_EVAL_QUESTIONS = "config/rag-eval.json";
    public static final String DEFAULT_EVAL_RESULTS = "data/day22-rag-eval.json";
    public static final String DEFAULT_EXACT_QUESTIONS = "config/rag-exact.json";
    public static final String DEFAULT_COMPARE_RESULTS = "data/day23-search-eval.json";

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
                DEFAULT_FIXED_COLLECTION, DEFAULT_TOP_K, DEFAULT_RETRIEVE_TOP_K,
                DEFAULT_SCORE_THRESHOLD, DEFAULT_RRF_K, DEFAULT_VECTOR_WEIGHT,
                DEFAULT_LEXICAL_WEIGHT, DEFAULT_REWRITE_TIMEOUT_SECONDS,
                DEFAULT_REWRITE_MAX_TOKENS, DEFAULT_INDEX_DB,
                DEFAULT_EVAL_QUESTIONS, DEFAULT_EVAL_RESULTS,
                DEFAULT_EXACT_QUESTIONS, DEFAULT_COMPARE_RESULTS,
                reason == null || reason.isBlank() ? "RAG выключен" : reason);
    }
}
