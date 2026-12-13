package ru.pyshkov.huginn.agent.hybrid;

import ru.pyshkov.huginn.core.Pricing;

import java.math.BigDecimal;
import java.util.List;

/** Самотест расчёта стоимости и агрегатов Дня 30. */
public final class HybridCostSelfTest {

    private static final double USD_RUB = HybridCost.DEFAULT_USD_RUB;

    public static void main(String[] args) {
        formula();
        aggregates();
        System.out.println("HybridCostSelfTest OK");
    }

    private static void formula() {
        HybridCost cost = cost();
        require(near(cost.requestCost(1_000_000, 0), 0.15 * USD_RUB),
                "вход: " + cost.requestCost(1_000_000, 0));
        require(near(cost.requestCost(0, 1_000_000), 0.60 * USD_RUB),
                "выход: " + cost.requestCost(0, 1_000_000));
        require(near(cost.requestCost(18, 3),
                        (18 / 1_000_000.0 * 0.15 + 3 / 1_000_000.0 * 0.60) * USD_RUB),
                "18/3: " + cost.requestCost(18, 3));
        require(cost.requestCost(null, null) == 0.0, "null-токены не нулевые");
        require(cost.requestCost(-5, -5) == 0.0, "отрицательные токены не нулевые");
        require(HybridCost.estimateTokens(0) == 0, "estimate(0)");
        require(HybridCost.estimateTokens(1) == 1, "estimate(1)");
        require(HybridCost.estimateTokens(3) == 1, "estimate(3)");
        require(HybridCost.estimateTokens(4) == 2, "estimate(4)");
        require(HybridCost.estimateTokens(58) == 20, "estimate(58)");
        require(cost.allCloudCost(0, 0) == 0.0, "allCloud(0,0)");

        HybridOutcome local = localOutcome("simple-1", "LOCAL_FIRST", true, "OK",
                "391", 100, 34, 4, 3);
        require(local.costRub() == 0.0, "локальная цена не нулевая");
        require(local.allCloudRub() > 0.0, "allCloudRub локального хода не посчитан");
        require(local.fullyLocal(), "полностью локальный ход не распознан");

        HybridOutcome privateLocal = localOutcome("private-1", "PRIVATE", true, "OK",
                "ответ", 200, 67, 2, 5);
        require(privateLocal.fullyLocal(), "приватный локальный ход не полностью локальный");

        HybridOutcome invalidLocal = localOutcome("simple-1", "LOCAL_FIRST", false,
                "MISSING_FACTS", "неверно", 100, 34, 4, 7);
        require(invalidLocal.fullyLocal(),
                "провал локальной проверки без ошибки облака не считается локальным");

        HybridOutcome cloudErrored = localOutcome("simple-1", "LOCAL_FIRST", false,
                "MISSING_FACTS", "неверно", 100, 34, 4, 7,
                "Облако недоступно: boom");
        require(!cloudErrored.fullyLocal(),
                "ход с ошибкой облака учтён как полностью локальный");

        HybridOutcome cloudRoute = new HybridOutcome("strict-1", "strict",
                HybridExpect.LOCAL_OR_CLOUD, HybridOutcome.CLOUD, "TRUNCATED", true,
                false, "TRUNCATED", "облачный ответ", 1200, 900, 300, 0.002, 0.002,
                300, 100, 7, true, null);
        require(!cloudRoute.fullyLocal(), "облачный ход учтён как полностью локальный");
    }

    private static void aggregates() {
        HybridOutcome local = localOutcome("simple-1", "LOCAL_FIRST", true, "OK",
                "391", 100, 34, 4, 3);
        HybridOutcome privateLocal = localOutcome("private-1", "PRIVATE", true, "OK",
                "ответ", 200, 67, 2, 5);
        HybridOutcome invalidLocal = localOutcome("complex-1", "LOCAL_FIRST", false,
                "TRUNCATED", "обрезано", 100, 34, 4, 7);
        HybridOutcome fallback = new HybridOutcome("strict-1", "strict",
                HybridExpect.LOCAL_OR_CLOUD, HybridOutcome.CLOUD, "TRUNCATED", true,
                false, "TRUNCATED", "облачный ответ", 1200, 900, 300, 0.002, 0.002,
                300, 100, 7, true, null);
        HybridOutcome cloudErrored = localOutcome("complex-2", "LOCAL_FIRST", false,
                "MISSING_FACTS", "неверно", 100, 34, 4, 7,
                "Облако недоступно: boom");
        HybridOutcome longContext = new HybridOutcome("long-1", "long",
                HybridExpect.CLOUD, HybridOutcome.CLOUD, HybridRouter.LONG_CONTEXT,
                false, false, "OK", "12", 2400, 11_000, 2, 0.0003, 0.0003,
                33_000, 11_000, 0, true, null);

        List<HybridOutcome> results = List.of(local, privateLocal, invalidLocal,
                cloudErrored, fallback, longContext);
        HybridReport.Summary summary = HybridCost.summarize(results, 20);
        require(summary.total() == 20, "summary.total: " + summary.total());
        require(summary.local() == 4, "summary.local: " + summary.local());
        require(summary.cloud() == 2, "summary.cloud: " + summary.cloud());
        require(summary.privateLocal() == 1,
                "summary.privateLocal: " + summary.privateLocal());
        require(summary.longContext() == 1,
                "summary.longContext: " + summary.longContext());
        require(summary.fallbacks() == 1,
                "summary.fallbacks: " + summary.fallbacks());
        require(near(summary.actualCloudRub(), 0.002 + 0.0003),
                "actualCloudRub: " + summary.actualCloudRub());
        double expectedAll = local.allCloudRub() + privateLocal.allCloudRub()
                + invalidLocal.allCloudRub() + cloudErrored.allCloudRub()
                + 0.002 + 0.0003;
        require(near(summary.allCloudRub(), HybridCost.round4(expectedAll)),
                "allCloudRub: " + summary.allCloudRub() + " vs " + expectedAll);
        require(near(summary.savedRub(),
                        HybridCost.round4(expectedAll - 0.002 - 0.0003)),
                "savedRub: " + summary.savedRub());
        require(summary.keptChars() == 100L + 3 + 200L + 5 + 100L + 7,
                "keptChars: " + summary.keptChars());
        require(summary.keptPromptTokens() == 34L + 67 + 34,
                "keptPromptTokens: " + summary.keptPromptTokens());
        require(summary.keptAnswerTokens() == 4L + 2 + 4,
                "keptAnswerTokens: " + summary.keptAnswerTokens());
        require(summary.localSharePercent() == 20.0,
                "localSharePercent: " + summary.localSharePercent());
        require(summary.savedPercent() > 30.0 && summary.savedPercent() < 70.0,
                "savedPercent: " + summary.savedPercent());

        HybridReport.Summary empty = HybridCost.summarize(List.of(), 0);
        require(empty.total() == 0 && empty.local() == 0 && empty.cloud() == 0,
                "пустая сводка");
        require(empty.localSharePercent() == 0.0 && empty.savedPercent() == 0.0,
                "пустые проценты");
        require(HybridCost.summarize(results, 0).total() == results.size(),
                "total по числу результатов");
    }

    private static HybridOutcome localOutcome(String id, String reason, boolean valid,
                                              String code, String answer,
                                              int promptChars, int promptTokens,
                                              int answerTokens, int answerChars) {
        return localOutcome(id, reason, valid, code, answer, promptChars, promptTokens,
                answerTokens, answerChars, null);
    }

    private static HybridOutcome localOutcome(String id, String reason, boolean valid,
                                              String code, String answer,
                                              int promptChars, int promptTokens,
                                              int answerTokens, int answerChars,
                                              String error) {
        String text = "а".repeat(answerChars);
        return new HybridOutcome(id, "simple", HybridExpect.LOCAL_OR_CLOUD,
                HybridOutcome.LOCAL, reason, true, valid, code, text, 100, promptTokens,
                answerTokens, 0.0,
                HybridCost.round4(cost().allCloudCost(promptChars, answerChars)),
                promptChars, promptTokens, answerTokens, true, error);
    }

    private static HybridCost cost() {
        return new HybridCost(new Pricing(new BigDecimal("0.15"),
                new BigDecimal("0.60"), "USD"), USD_RUB);
    }

    private static boolean near(double left, double right) {
        return Math.abs(left - right) < 1e-9;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
