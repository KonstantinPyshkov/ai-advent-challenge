package ru.pyshkov.huginn.agent.hybrid;

import java.util.List;

/**
 * JSON-отчёт прогона Дня 30 ({@code data/day30/hybrid-run.json}).
 *
 * <p>Отчёт пишется после каждого хода как partial, а на завершении — со
 * статусом {@code completed} и сводкой. Офлайн-запросы дописываются в
 * {@code offline} и в счётчики прогона не входят.</p>
 *
 * @param day                    номер дня
 * @param scenario               сценарий прогона
 * @param status                 статус: {@code running}, {@code completed},
 *                               {@code stopped} или {@code failed}
 * @param startedAt              время старта
 * @param finishedAt             время завершения или {@code null}
 * @param localModel             локальная модель
 * @param cloudModel             облачная модель
 * @param localNumCtx            окно локального контекста
 * @param localMaxOutputTokens   лимит ответа локальной модели
 * @param cloudMaxOutputTokens   лимит ответа облака
 * @param usdRub                 курс доллара к рублю
 * @param cloudAvailableAtStart  было ли облако доступно на старте
 * @param results                результаты запросов прогона
 * @param summary                сводка
 * @param offline                офлайн-запросы вне счётчиков
 */
public record HybridReport(
        int day,
        String scenario,
        String status,
        String startedAt,
        String finishedAt,
        String localModel,
        String cloudModel,
        int localNumCtx,
        int localMaxOutputTokens,
        int cloudMaxOutputTokens,
        double usdRub,
        boolean cloudAvailableAtStart,
        List<Result> results,
        Summary summary,
        List<Offline> offline
) {

    public static final int VERSION = 30;
    public static final String RUNNING = "running";
    public static final String COMPLETED = "completed";
    public static final String STOPPED = "stopped";
    public static final String FAILED = "failed";

    public HybridReport {
        day = day <= 0 ? VERSION : day;
        scenario = scenario == null ? "" : scenario;
        status = status == null || status.isBlank() ? RUNNING : status;
        startedAt = startedAt == null ? "" : startedAt;
        finishedAt = finishedAt == null || finishedAt.isBlank() ? null : finishedAt;
        localModel = localModel == null ? "" : localModel;
        cloudModel = cloudModel == null ? "" : cloudModel;
        results = results == null ? List.of() : List.copyOf(results);
        summary = summary == null
                ? new Summary(0, 0, 0, 0, 0, 0, 0.0, 0.0, 0.0, 0, 0, 0, 0.0, 0.0)
                : summary;
        offline = offline == null ? List.of() : List.copyOf(offline);
    }

    /** Отчёт на старте прогона: результатов ещё нет. */
    public static HybridReport create(String scenario, String startedAt,
                                      String localModel, String cloudModel,
                                      int localNumCtx, int localMaxOutputTokens,
                                      int cloudMaxOutputTokens, double usdRub,
                                      boolean cloudAvailableAtStart) {
        return new HybridReport(VERSION, scenario, RUNNING, startedAt, null,
                localModel, cloudModel, localNumCtx, localMaxOutputTokens,
                cloudMaxOutputTokens, usdRub, cloudAvailableAtStart,
                List.of(), null, List.of());
    }

    public HybridReport withResults(List<Result> values, Summary value) {
        return new HybridReport(day, scenario, status, startedAt, finishedAt,
                localModel, cloudModel, localNumCtx, localMaxOutputTokens,
                cloudMaxOutputTokens, usdRub, cloudAvailableAtStart,
                values, value, offline);
    }

    public HybridReport withStatus(String value, String finished) {
        return new HybridReport(day, scenario, value, startedAt, finished,
                localModel, cloudModel, localNumCtx, localMaxOutputTokens,
                cloudMaxOutputTokens, usdRub, cloudAvailableAtStart,
                results, summary, offline);
    }

    public HybridReport withOffline(List<Offline> values) {
        return new HybridReport(day, scenario, status, startedAt, finishedAt,
                localModel, cloudModel, localNumCtx, localMaxOutputTokens,
                cloudMaxOutputTokens, usdRub, cloudAvailableAtStart,
                results, summary, values);
    }

    /**
     * Результат одного запроса прогона.
     *
     * @param queryId          id запроса
     * @param category         категория
     * @param expectedRoute    ожидаемый маршрут
     * @param route            фактический маршрут
     * @param reason           причина решения
     * @param localAttempt     был ли локальный вызов
     * @param localValid       прошёл ли локальный ответ проверку
     * @param validationCode   код проверки
     * @param latencyMs        длительность хода
     * @param promptTokens     токены запроса
     * @param completionTokens токены ответа
     * @param costRub          фактическая стоимость в рублях
     * @param allCloudRub      стоимость при полностью облачном ходе
     * @param localPromptChars знаков локального промпта
     * @param localPromptTokens оценка токенов локального промпта
     * @param localAnswerTokens оценка токенов локального ответа
     * @param cloudAvailable   было ли облако доступно
     * @param answerChars      длина ответа в знаках
     * @param error            ошибка облака или {@code null}
     */
    public record Result(String queryId, String category, String expectedRoute,
                         String route, String reason, boolean localAttempt,
                         boolean localValid, String validationCode, long latencyMs,
                         int promptTokens, int completionTokens, double costRub,
                         double allCloudRub, int localPromptChars,
                         int localPromptTokens, int localAnswerTokens,
                         boolean cloudAvailable, int answerChars, String error) {
    }

    /**
     * Сводка прогона.
     *
     * @param total             всего запросов в плане
     * @param local             ответов, отданных локально
     * @param cloud             запросов, ушедших в облако
     * @param privateLocal      из локальных — приватных
     * @param longContext       из облачных — по длинному контексту
     * @param fallbacks         из облачных — после провала локальной проверки
     * @param actualCloudRub    фактическая стоимость облака
     * @param allCloudRub       стоимость, если бы всё ушло в облако
     * @param savedRub          экономия
     * @param keptChars         знаков, обработанных полностью локально
     * @param keptPromptTokens  токенов промпта, обработанных локально
     * @param keptAnswerTokens  токенов ответа, обработанных локально
     * @param localSharePercent доля локальных ответов
     * @param savedPercent      доля экономии от полностью облачной стоимости
     */
    public record Summary(int total, int local, int cloud, int privateLocal,
                          int longContext, int fallbacks, double actualCloudRub,
                          double allCloudRub, double savedRub, long keptChars,
                          long keptPromptTokens, long keptAnswerTokens,
                          double localSharePercent, double savedPercent) {
    }

    /**
     * Офлайн-запрос: вне счётчиков прогона.
     *
     * @param queryId     id запроса
     * @param route       маршрут
     * @param reason      причина
     * @param localValid  прошёл ли локальный ответ проверку
     * @param latencyMs   длительность
     * @param answerChars длина ответа в знаках
     */
    public record Offline(String queryId, String route, String reason,
                          boolean localValid, long latencyMs, int answerChars) {
    }
}
