package ru.pyshkov.huginn.agent.rag;

/**
 * Параметры двухэтапного RAG-поиска.
 *
 * <p>{@code retrieveTopK} кандидатов забирается из каждого источника (вектор и
 * лексика), после порога и слияния в контекст попадает {@code topK}. Значения
 * новые для конфига Дня 23, поэтому у всех есть дефолты из {@link #defaults()}.</p>
 *
 * @param retrieveTopK         сколько кандидатов забирать до фильтрации, 5..50
 * @param topK                 сколько чанков попадает в контекст, 1..20
 * @param scoreThreshold       минимальная косинусная близость, 0..1
 * @param rrfK                 константа сглаживания RRF, 10..1000
 * @param vectorWeight         вес векторного списка в RRF, больше 0
 * @param lexicalWeight        вес лексического списка в RRF, больше 0
 * @param rewriteTimeoutSeconds таймаут переформулировки, 1..60
 * @param rewriteMaxTokens     лимит токенов переформулировки, 16..256
 */
public record RagSearchConfig(int retrieveTopK,
                              int topK,
                              double scoreThreshold,
                              int rrfK,
                              double vectorWeight,
                              double lexicalWeight,
                              int rewriteTimeoutSeconds,
                              int rewriteMaxTokens) {

    /** Значение {@code retrieveTopK} по умолчанию. */
    public static final int DEFAULT_RETRIEVE_TOP_K = 20;
    /** Значение {@code topK} по умолчанию. */
    public static final int DEFAULT_TOP_K = 5;
    /** Значение {@code scoreThreshold} по умолчанию. */
    public static final double DEFAULT_SCORE_THRESHOLD = 0.45;
    /** Значение {@code rrfK} по умолчанию. */
    public static final int DEFAULT_RRF_K = 60;
    /** Значение {@code vectorWeight} по умолчанию. */
    public static final double DEFAULT_VECTOR_WEIGHT = 1.0;
    /** Значение {@code lexicalWeight} по умолчанию. */
    public static final double DEFAULT_LEXICAL_WEIGHT = 1.0;
    /** Значение {@code rewriteTimeoutSeconds} по умолчанию. */
    public static final int DEFAULT_REWRITE_TIMEOUT_SECONDS = 10;
    /** Значение {@code rewriteMaxTokens} по умолчанию. */
    public static final int DEFAULT_REWRITE_MAX_TOKENS = 60;

    public RagSearchConfig {
        if (retrieveTopK < 5 || retrieveTopK > 50) {
            throw new IllegalArgumentException(
                    "retrieveTopK должен быть от 5 до 50: " + retrieveTopK);
        }
        if (topK < 1 || topK > 20) {
            throw new IllegalArgumentException("topK должен быть от 1 до 20: " + topK);
        }
        if (topK > retrieveTopK) {
            throw new IllegalArgumentException("topK не может быть больше retrieveTopK: "
                    + topK + " > " + retrieveTopK);
        }
        if (!Double.isFinite(scoreThreshold) || scoreThreshold < 0 || scoreThreshold > 1) {
            throw new IllegalArgumentException(
                    "scoreThreshold должен быть от 0 до 1: " + scoreThreshold);
        }
        if (rrfK < 10 || rrfK > 1000) {
            throw new IllegalArgumentException("rrfK должен быть от 10 до 1000: " + rrfK);
        }
        if (!Double.isFinite(vectorWeight) || vectorWeight <= 0) {
            throw new IllegalArgumentException(
                    "vectorWeight должен быть положительным: " + vectorWeight);
        }
        if (!Double.isFinite(lexicalWeight) || lexicalWeight <= 0) {
            throw new IllegalArgumentException(
                    "lexicalWeight должен быть положительным: " + lexicalWeight);
        }
        if (rewriteTimeoutSeconds < 1 || rewriteTimeoutSeconds > 60) {
            throw new IllegalArgumentException(
                    "rewriteTimeoutSeconds должен быть от 1 до 60: " + rewriteTimeoutSeconds);
        }
        if (rewriteMaxTokens < 16 || rewriteMaxTokens > 256) {
            throw new IllegalArgumentException(
                    "rewriteMaxTokens должен быть от 16 до 256: " + rewriteMaxTokens);
        }
    }

    /** Дефолтные параметры поиска. */
    public static RagSearchConfig defaults() {
        return new RagSearchConfig(DEFAULT_RETRIEVE_TOP_K, DEFAULT_TOP_K,
                DEFAULT_SCORE_THRESHOLD, DEFAULT_RRF_K, DEFAULT_VECTOR_WEIGHT,
                DEFAULT_LEXICAL_WEIGHT, DEFAULT_REWRITE_TIMEOUT_SECONDS,
                DEFAULT_REWRITE_MAX_TOKENS);
    }
}
