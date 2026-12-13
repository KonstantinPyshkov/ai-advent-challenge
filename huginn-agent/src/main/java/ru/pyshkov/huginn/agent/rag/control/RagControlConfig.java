package ru.pyshkov.huginn.agent.rag.control;

/**
 * Конфигурация отдельного контрольного прогона Дня 28.
 *
 * <p>{@code problem} заполняется загрузчиком, если файл отсутствует, не читается
 * или не проходит валидацию. Такой конфиг не роняет приложение: контрольный
 * прогон просто выключен, а причина видна в статусе. Поле не является частью
 * JSON-файла.</p>
 *
 * @param enabled         включён ли контрольный прогон
 * @param questionsPath   путь к 10 контрольным вопросам
 * @param trapsPath       путь к 5 ловушкам
 * @param resultsLocal    путь к отчёту локальной модели
 * @param resultsCloud    путь к отчёту облачной модели
 * @param topK            число фрагментов полного режима, по умолчанию 5
 * @param reducedTopK     число фрагментов сокращённого режима, по умолчанию 2
 * @param maxRetries      число ретраев сверх первой попытки, по умолчанию 2
 * @param maxOutputTokens лимит ответа модели, по умолчанию 600
 * @param schemaVersion   версия строгой JSON-схемы ответа
 * @param problem         причина недоступности конфига или {@code null}
 */
public record RagControlConfig(
        boolean enabled,
        String questionsPath,
        String trapsPath,
        String resultsLocal,
        String resultsCloud,
        int topK,
        int reducedTopK,
        int maxRetries,
        int maxOutputTokens,
        String schemaVersion,
        String problem
) {

    public static final int DEFAULT_TOP_K = 5;
    public static final int DEFAULT_REDUCED_TOP_K = 2;
    public static final int DEFAULT_MAX_RETRIES = 2;
    public static final int DEFAULT_MAX_OUTPUT_TOKENS = 600;
    public static final String DEFAULT_SCHEMA_VERSION = "strict-json-v1";
    public static final String DEFAULT_QUESTIONS = "config/day28/rag-eval.json";
    public static final String DEFAULT_TRAPS = "config/day28/rag-traps.json";
    public static final String DEFAULT_RESULTS_LOCAL = "data/day28/control-local.json";
    public static final String DEFAULT_RESULTS_CLOUD = "data/day28/control-cloud.json";

    public RagControlConfig {
        questionsPath = textOr(questionsPath, DEFAULT_QUESTIONS);
        trapsPath = textOr(trapsPath, DEFAULT_TRAPS);
        resultsLocal = textOr(resultsLocal, DEFAULT_RESULTS_LOCAL);
        resultsCloud = textOr(resultsCloud, DEFAULT_RESULTS_CLOUD);
        schemaVersion = textOr(schemaVersion, DEFAULT_SCHEMA_VERSION);
    }

    /** Конфиг прочитан и проверен без ошибок. */
    public boolean configured() {
        return problem == null;
    }

    /** Прогон можно запускать: конфиг корректен и включён. */
    public boolean usable() {
        return problem == null && enabled;
    }

    /** Путь отчёта для роли {@code local} или {@code cloud}. */
    public String resultsPath(String role) {
        return "cloud".equalsIgnoreCase(role) ? resultsCloud : resultsLocal;
    }

    /** Безопасный конфиг-заглушка: прогон выключен. */
    public static RagControlConfig disabled(String reason) {
        return new RagControlConfig(false, DEFAULT_QUESTIONS, DEFAULT_TRAPS,
                DEFAULT_RESULTS_LOCAL, DEFAULT_RESULTS_CLOUD, DEFAULT_TOP_K,
                DEFAULT_REDUCED_TOP_K, DEFAULT_MAX_RETRIES, DEFAULT_MAX_OUTPUT_TOKENS,
                DEFAULT_SCHEMA_VERSION,
                reason == null || reason.isBlank() ? "Контрольный прогон выключен" : reason);
    }

    private static String textOr(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }
}
