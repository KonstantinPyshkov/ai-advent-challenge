package ru.pyshkov.huginn.agent.hybrid;

import ru.pyshkov.huginn.core.Pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Стоимость гибридного прогона в рублях.
 *
 * <p>Формула: {@code (prompt/1e6*input + completion/1e6*output) * usdRub}.
 * Цены берутся из {@link Pricing} облачного дескриптора (0,15 / 0,60 USD за
 * миллион токенов). Для локального хода фактическая стоимость нулевая, а
 * {@code allCloudRub} считается по оценке токенов {@code chars/3}.</p>
 */
public final class HybridCost {

    /** Курс для отчёта Дня 30. */
    public static final double DEFAULT_USD_RUB = 82.14;

    private final BigDecimal inputPerMillion;
    private final BigDecimal outputPerMillion;
    private final double usdRub;

    public HybridCost(Pricing pricing, double usdRub) {
        if (pricing == null) {
            throw new IllegalArgumentException("Цены облачной модели обязательны");
        }
        this.inputPerMillion = pricing.inputPerMillion() == null
                ? BigDecimal.ZERO : pricing.inputPerMillion();
        this.outputPerMillion = pricing.outputPerMillion() == null
                ? BigDecimal.ZERO : pricing.outputPerMillion();
        this.usdRub = usdRub <= 0 ? DEFAULT_USD_RUB : usdRub;
    }

    /**
     * Стоимость запроса в рублях.
     *
     * @param promptTokens     токены промпта
     * @param completionTokens токены ответа
     * @return стоимость или {@code 0}, если данные не заданы
     */
    public double requestCost(Integer promptTokens, Integer completionTokens) {
        int prompt = promptTokens == null ? 0 : Math.max(0, promptTokens);
        int completion = completionTokens == null ? 0 : Math.max(0, completionTokens);
        double usd = prompt / 1_000_000.0 * inputPerMillion.doubleValue()
                + completion / 1_000_000.0 * outputPerMillion.doubleValue();
        return usd * usdRub;
    }

    /**
     * Стоимость хода, если бы он целиком ушёл в облако: токены оцениваются по
     * знакам промпта и ответа.
     *
     * @param promptChars знаков промпта
     * @param answerChars знаков ответа
     * @return стоимость в рублях
     */
    public double allCloudCost(int promptChars, int answerChars) {
        return requestCost(estimateTokens(promptChars), estimateTokens(answerChars));
    }

    /** Оценка токенов {@code chars/3} с округлением вверх. */
    public static int estimateTokens(int chars) {
        if (chars <= 0) {
            return 0;
        }
        return (int) Math.ceil(chars / 3.0);
    }

    /** Округление до четырёх знаков: рубли в отчёте не должны «шуметь». */
    public static double round4(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP)
                .doubleValue();
    }

    /** Округление процента до одного знака. */
    public static double round1(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP)
                .doubleValue();
    }

    /**
     * Агрегаты отчёта: счётчики маршрутов, стоимость, экономия и сохранённые
     * локально знаки. {@code kept}-поля учитывают только полностью локальные
     * ходы; офлайн-запросы в результаты прогона не входят.
     *
     * @param results результаты прогона
     * @param total   всего запросов в плане
     * @return сводка для JSON-отчёта и статуса
     */
    public static HybridReport.Summary summarize(List<HybridOutcome> results, int total) {
        List<HybridOutcome> values = results == null ? List.of() : results;
        int local = 0;
        int cloud = 0;
        int privateLocal = 0;
        int longContext = 0;
        int fallbacks = 0;
        double actualCloudRub = 0.0;
        double allCloudRub = 0.0;
        long keptChars = 0;
        long keptPromptTokens = 0;
        long keptAnswerTokens = 0;
        for (HybridOutcome outcome : values) {
            if (outcome == null) {
                continue;
            }
            if (HybridOutcome.LOCAL.equals(outcome.route())) {
                local++;
                if (HybridRouter.PRIVATE.equals(outcome.reason())) {
                    privateLocal++;
                }
            } else if (HybridOutcome.CLOUD.equals(outcome.route())) {
                cloud++;
                if (HybridRouter.LONG_CONTEXT.equals(outcome.reason())) {
                    longContext++;
                }
                if (outcome.localAttempt()) {
                    fallbacks++;
                }
            }
            actualCloudRub += outcome.costRub();
            allCloudRub += outcome.allCloudRub();
            if (outcome.fullyLocal()) {
                keptChars += (long) outcome.localPromptChars() + outcome.answerChars();
                keptPromptTokens += outcome.localPromptTokens();
                keptAnswerTokens += outcome.localAnswerTokens();
            }
        }
        int planTotal = total > 0 ? total : values.size();
        double savedRub = allCloudRub - actualCloudRub;
        double localShare = planTotal <= 0 ? 0.0
                : round1(100.0 * local / planTotal);
        double savedPercent = allCloudRub <= 0 ? 0.0
                : round1(100.0 * savedRub / allCloudRub);
        return new HybridReport.Summary(planTotal, local, cloud, privateLocal,
                longContext, fallbacks, round4(actualCloudRub), round4(allCloudRub),
                round4(savedRub), keptChars, keptPromptTokens, keptAnswerTokens,
                localShare, savedPercent);
    }
}
