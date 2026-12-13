package ru.pyshkov.huginn.agent.hybrid;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Конфигурация гибридного режима Дня 30.
 *
 * <p>{@code problem} заполняется загрузчиком, если файл отсутствует, не читается
 * или не проходит проверку. Такой конфиг не роняет приложение: режим просто
 * выключен, а причина видна в статусе. Поле не является частью JSON-файла.</p>
 *
 * @param version              версия формата
 * @param enabled              включён ли режим
 * @param localModel           имя локальной модели для отчёта и панели
 * @param localNumCtx          окно контекста локальной модели
 * @param localMaxOutputTokens лимит ответа локальной модели
 * @param cloudModel           модель облака
 * @param cloudMaxOutputTokens лимит ответа облака
 * @param cloudTimeoutSeconds  таймаут облачного запроса
 * @param localTimeoutSeconds  таймаут локального запроса
 * @param probeTimeoutMs       таймаут пробы облака
 * @param probeCacheMs         время кэширования результата пробы
 * @param minAnswerChars       минимум знаков для ответа без ожиданий
 * @param budgetReserveTokens  запас окна локального контекста
 * @param temperature          температура генерации
 * @param offlineProbeUrl      адрес заведомо недоступного облака для офлайн-проверки
 * @param scenarios            сценарии прогона по id
 * @param problem              причина недоступности конфига или {@code null}
 */
public record HybridConfig(
        int version,
        boolean enabled,
        String localModel,
        int localNumCtx,
        int localMaxOutputTokens,
        String cloudModel,
        int cloudMaxOutputTokens,
        int cloudTimeoutSeconds,
        int localTimeoutSeconds,
        int probeTimeoutMs,
        int probeCacheMs,
        int minAnswerChars,
        int budgetReserveTokens,
        double temperature,
        String offlineProbeUrl,
        Map<String, Scenario> scenarios,
        String problem
) {

    public static final int VERSION = 1;
    public static final String SCENARIO_RUN = "run";
    public static final String SCENARIO_SMOKE = "smoke";
    public static final String DEFAULT_LOCAL_MODEL = "qwen3.5:9b-mlx";
    public static final String DEFAULT_CLOUD_MODEL = "deepseek-flash";
    public static final String DEFAULT_OFFLINE_PROBE_URL = "http://127.0.0.1:1";

    public HybridConfig {
        localModel = textOr(localModel, DEFAULT_LOCAL_MODEL);
        cloudModel = textOr(cloudModel, DEFAULT_CLOUD_MODEL);
        offlineProbeUrl = textOr(offlineProbeUrl, DEFAULT_OFFLINE_PROBE_URL);
        scenarios = immutableMap(scenarios);
        version = version <= 0 ? VERSION : version;
        localNumCtx = localNumCtx <= 0 ? 8192 : localNumCtx;
        localMaxOutputTokens = localMaxOutputTokens <= 0 ? 400 : localMaxOutputTokens;
        cloudMaxOutputTokens = cloudMaxOutputTokens <= 0 ? 900 : cloudMaxOutputTokens;
        cloudTimeoutSeconds = cloudTimeoutSeconds <= 0 ? 120 : cloudTimeoutSeconds;
        localTimeoutSeconds = localTimeoutSeconds <= 0 ? 300 : localTimeoutSeconds;
        probeTimeoutMs = probeTimeoutMs <= 0 ? 1500 : probeTimeoutMs;
        probeCacheMs = Math.max(0, probeCacheMs);
        minAnswerChars = Math.max(0, minAnswerChars);
        budgetReserveTokens = Math.max(0, budgetReserveTokens);
    }

    /** Конфиг прочитан и проверен без ошибок. */
    public boolean configured() {
        return problem == null;
    }

    /** Режим можно запускать: конфиг корректен и включён. */
    public boolean usable() {
        return problem == null && enabled;
    }

    /** Сценарий по id или {@code null}. */
    public Scenario scenario(String id) {
        return id == null ? null : scenarios.get(id.strip());
    }

    /** Сценарий по умолчанию: {@code run}. */
    public String defaultScenario() {
        return scenarios.containsKey(SCENARIO_RUN) ? SCENARIO_RUN : SCENARIO_SMOKE;
    }

    /** Безопасный конфиг-заглушка: режим выключен. */
    public static HybridConfig disabled(String reason) {
        return new HybridConfig(VERSION, false, DEFAULT_LOCAL_MODEL, 8192, 400,
                DEFAULT_CLOUD_MODEL, 900, 120, 300, 1500, 5000, 40, 400, 0.0,
                DEFAULT_OFFLINE_PROBE_URL, Map.of(),
                reason == null || reason.isBlank()
                        ? "Гибридный режим выключен" : reason);
    }

    private static String textOr(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }

    private static <T> Map<String, T> immutableMap(Map<String, T> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    /**
     * Сценарий прогона.
     *
     * @param id          {@code run} или {@code smoke}
     * @param queriesPath путь к файлу запросов
     * @param reportPath  путь к JSON-отчёту
     * @param ids         подмножество запросов в порядке прогона;
     *                    {@code null} — все запросы файла
     */
    public record Scenario(String id, String queriesPath, String reportPath,
                           List<String> ids) {
        public Scenario {
            id = id == null ? "" : id.strip();
            queriesPath = queriesPath == null ? "" : queriesPath.strip();
            reportPath = reportPath == null ? "" : reportPath.strip();
            ids = ids == null ? null : List.copyOf(ids);
        }

        /** Все запросы файла, а не подмножество. */
        public boolean allQueries() {
            return ids == null;
        }
    }
}
