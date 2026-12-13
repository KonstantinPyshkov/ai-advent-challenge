package ru.pyshkov.huginn.agent.rag.bench;

import java.util.List;

/** Самотест выбора победителя Дня 29: ничьи, бюджет, failed. */
public final class Day29RecommenderSelfTest {

    public static void main(String[] args) {
        moreCorrectWins();
        speedBreaksTie();
        ramBreaksTie();
        failedExcluded();
        memoryBudget();
        selectedArtifact();
        noEligible();
        System.out.println("Day29RecommenderSelfTest OK");
    }

    private static void moreCorrectWins() {
        Day29Report.Recommendation choice = new Day29Recommender().recommend(List.of(
                summary("v1", 7, 10, 20.0, 100, false, null),
                summary("v2", 8, 10, 10.0, 200, false, null),
                summary("v3", 6, 10, 30.0, 50, false, null)));
        require(choice != null, "нет выбора");
        require("v2".equals(choice.variantId()), "победитель: " + choice.variantId());
        require(choice.correct() == 8 && choice.total() == 10, "correct/total");
        require(choice.reason().contains("Верных 8"), "reason: " + choice.reason());
    }

    private static void speedBreaksTie() {
        Day29Report.Recommendation choice = new Day29Recommender().recommend(List.of(
                summary("v1", 8, 10, 20.0, 100, false, null),
                summary("v2", 8, 10, 25.0, 100, false, null)));
        require("v2".equals(choice.variantId()), "по скорости: " + choice.variantId());
        require(choice.reason().contains("выше скорость"), "reason: " + choice.reason());
    }

    private static void ramBreaksTie() {
        Day29Report.Recommendation choice = new Day29Recommender().recommend(List.of(
                summary("v1", 8, 10, 20.0, 100, false, null),
                summary("v2", 8, 10, 20.0, 50, false, null)));
        require("v2".equals(choice.variantId()), "по RAM: " + choice.variantId());
        require(choice.reason().contains("меньше RAM"), "reason: " + choice.reason());
    }

    private static void failedExcluded() {
        Day29Report.Recommendation choice = new Day29Recommender().recommend(List.of(
                summary("v1", 4, 10, 20.0, 100, false, null),
                summary("v2", 10, 10, 99.0, 10, true, "сбой"))) ;
        require(choice != null, "нет выбора без failed");
        require("v1".equals(choice.variantId()), "failed попал в выбор: "
                + choice.variantId());
    }

    private static void memoryBudget() {
        List<Day29Report.Summary> summaries = List.of(
                summary("v1", 9, 10, 20.0, 100, false, null),
                summary("v2", 7, 10, 30.0, 50, false, null),
                summary("v3", 10, 10, 10.0, 200, false, null));
        Day29Report.MemoryChoice choice = new Day29Recommender()
                .memoryChoice(summaries, 120);
        require(choice.variantId() != null, "нет выбора в бюджете");
        require("v1".equals(choice.variantId()), "в бюджете: " + choice.variantId());
        require(choice.budgetBytes() == 120, "budget: " + choice.budgetBytes());
        require(choice.reason().contains("120"), "reason: " + choice.reason());
        Day29Report.MemoryChoice tight = new Day29Recommender()
                .memoryChoice(summaries, 10);
        require(tight.variantId() == null, "при tight budget выбран: "
                + tight.variantId());
        require(tight.reason().contains("Ни один"), "reason: " + tight.reason());
    }

    private static void selectedArtifact() {
        List<Day29Variant> variants = List.of(variant("v1", 8192, "t1"),
                variant("v2", 2048, "t2"));
        Day29Report.Recommendation recommendation = new Day29Report.Recommendation(
                "v2", "Вариант 2", 8, 10, 200, 12.5, 900, "reason");
        Day29Report report = new Day29Report(Day29Report.VERSION, "full",
                Day29Report.COMPLETED, "2026-12-13T10:00:00Z",
                "2026-12-13T10:10:00Z", "data/day21-index.db", "structural", 5,
                400, "config/day29/rag-eval.json", variants, List.of(), List.of(),
                recommendation,
                new Day29Report.MemoryChoice(10L * 1024 * 1024 * 1024, "v2", "ok"),
                null);
        Day29Recommender.Selected selected = new Day29Recommender().selected(report);
        require(selected != null, "selected null");
        require("full".equals(selected.scenario()), "selected.scenario");
        require("model-2".equals(selected.model()), "selected.model");
        require(selected.numCtx() == 2048, "selected.numCtx");
        require("t2".equals(selected.template()), "selected.template");
        require(selected.correct() == 8 && selected.total() == 10, "selected.correct");
        require("data/day21-index.db".equals(selected.indexDb()), "selected.indexDb");
        require("structural".equals(selected.strategy()), "selected.strategy");
        require(selected.selectedAt() != null, "selected.selectedAt");
        Day29Report noRecommendation = new Day29Report(Day29Report.VERSION, "demo",
                Day29Report.COMPLETED, "a", "b", "index", "structural", 5, 400,
                "questions", variants, List.of(), List.of(), null, null, null);
        require(new Day29Recommender().selected(noRecommendation) == null,
                "selected без рекомендации");
    }

    private static void noEligible() {
        require(new Day29Recommender().recommend(List.of()) == null,
                "пустой выбор");
        Day29Report.Recommendation choice = new Day29Recommender().recommend(List.of(
                summary("v1", 1, 10, 1.0, 1, true, "сбой")));
        require(choice == null, "все failed должны давать null");
    }

    private static Day29Report.Summary summary(String id, int correct, int total,
                                               double tps, long ram,
                                               boolean failed, String error) {
        return new Day29Report.Summary(id, "Вариант " + id, "model-" + id,
                "nvfp4", 8192, "t1", correct, correct, total, correct, 0, ram, ram,
                tps, 100, 1000, 5, 5, failed, error);
    }

    private static Day29Variant variant(String id, int numCtx, String template) {
        return new Day29Variant(id, "Вариант " + id, "model-" + id.substring(1),
                "nvfp4", numCtx, template);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
