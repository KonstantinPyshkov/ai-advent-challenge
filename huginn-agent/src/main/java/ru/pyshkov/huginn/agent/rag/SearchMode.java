package ru.pyshkov.huginn.agent.rag;

/**
 * Режим RAG-поиска: какие этапы выполняются после векторного поиска.
 *
 * <p>{@code vector} — только векторный поиск (V1); {@code vector-threshold} —
 * вектор с порогом (V2); {@code vector-lexical} — порог и слияние с BM25 (V3);
 * {@code full} — то же с переформулировкой запроса (V4).</p>
 */
public enum SearchMode {

    /** Только векторный поиск: top-K напрямую из выдачи Qdrant. */
    VECTOR("vector", false, false, false),

    /** Векторный поиск с отсечением кандидатов ниже порога. */
    VECTOR_THRESHOLD("vector-threshold", true, false, false),

    /** Вектор с порогом плюс лексический поиск BM25 и слияние RRF. */
    VECTOR_LEXICAL("vector-lexical", true, true, false),

    /** Вектор с порогом, лексика и переформулировка запроса моделью. */
    FULL("full", true, true, true);

    private final String id;
    private final boolean threshold;
    private final boolean lexical;
    private final boolean rewrite;

    SearchMode(String id, boolean threshold, boolean lexical, boolean rewrite) {
        this.id = id;
        this.threshold = threshold;
        this.lexical = lexical;
        this.rewrite = rewrite;
    }

    /** Идентификатор режима для конфига, API и UI. */
    public String id() {
        return id;
    }

    /** Применяется ли порог {@code scoreThreshold}. */
    public boolean threshold() {
        return threshold;
    }

    /** Выполняется ли лексический поиск BM25 и слияние RRF. */
    public boolean lexical() {
        return lexical;
    }

    /** Запрашивается ли переформулировка вопроса моделью. */
    public boolean rewrite() {
        return rewrite;
    }

    /**
     * Ищет режим по идентификатору.
     *
     * @param id идентификатор из конфига или API
     * @return режим
     * @throws IllegalArgumentException если идентификатор неизвестен
     */
    public static SearchMode fromId(String id) {
        if (id != null) {
            String value = id.strip();
            for (SearchMode mode : values()) {
                if (mode.id.equals(value)) {
                    return mode;
                }
            }
        }
        throw new IllegalArgumentException("Неизвестный режим RAG-поиска: " + id
                + ". Допустимые: vector, vector-threshold, vector-lexical, full");
    }
}
