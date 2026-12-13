package ru.pyshkov.huginn.agent.rag.bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Самотест атомарного хранилища отчётов Дня 29. */
public final class Day29ReportStoreSelfTest {

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day29-report");
        try {
            completed(root);
            partial(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("Day29ReportStoreSelfTest OK");
    }

    private static void completed(Path root) throws Exception {
        Day29Variant variant = new Day29Variant("v1", "9b · 4 бита · ctx 8192 · T1",
                "qwen3.5:9b-mlx", "nvfp4", 8192, "t1");
        Day29Result result = result("v1", "elena-kopeika", true, 1234, 120, 0.0);
        Day29Report.Summary summary = Day29Report.Summary.of(variant, List.of(result),
                null);
        Day29Report.Recommendation recommendation = new Day29Report.Recommendation(
                "v1", variant.label(), 1, 1, 9663676416L, 23.4, 420, "reason");
        Day29Report report = Day29Report.create("full", "data/day21-index.db",
                        "structural", 5, 400, "config/day29/rag-eval.json", List.of(variant))
                .withResults(List.of(result), List.of(summary))
                .withFinished(Instant.now().toString())
                .withStatus(Day29Report.COMPLETED, null)
                .withRecommendation(recommendation,
                        new Day29Report.MemoryChoice(12884901888L, "v1", "ok"));
        Path file = root.resolve("sub/bench-full.json");
        Day29ReportStore store = new Day29ReportStore();
        store.save(report, file);
        require(Files.isRegularFile(file), "отчёт не создан");
        require(noTemps(file.getParent()), "остались temp-файлы");
        Day29Report loaded = store.load(file);
        require(loaded.version() == Day29Report.VERSION, "version");
        require("full".equals(loaded.scenario()), "scenario");
        require(Day29Report.COMPLETED.equals(loaded.status()), "status");
        require(loaded.results().size() == 1, "results");
        require(loaded.summary().size() == 1, "summary");
        require(loaded.summary().get(0).correct() == 1, "summary.correct");
        require(loaded.recommendation() != null, "recommendation");
        require("v1".equals(loaded.recommendation().variantId()), "recommendation.id");
        require(loaded.memoryChoice() != null, "memoryChoice");
        require(loaded.memoryChoice().budgetBytes() == 12884901888L, "budget");
        require(loaded.finishedAt() != null, "finishedAt");

        Path selected = root.resolve("config/selected.json");
        store.saveValue(new Day29Recommender.Selected("full", "qwen3.5:9b-mlx",
                "nvfp4", 8192, "t1", 5, 1, 1, 9663676416L, 23.4, 420,
                "data/day21-index.db", "structural", Instant.now().toString(),
                "reason"), selected);
        require(Files.isRegularFile(selected), "selected.json не создан");
        require(Files.readString(selected).contains("\"numCtx\" : 8192"),
                "selected.json без numCtx");
    }

    private static void partial(Path root) throws Exception {
        Day29Variant variant = new Day29Variant("v2", "Вариант 2", "model",
                "mxfp8", 8192, "t1");
        Day29Result failed = new Day29Result("v2", "q1", 0, false, false, false,
                false, "", 0, 0, 0, 0, 0, 0, 0.0, 10, 5, 5, true,
                "сбой модели", List.of("ошибка модели"));
        Day29Report.Summary summary = Day29Report.Summary.of(variant, List.of(failed),
                "сбой модели");
        Day29Report report = Day29Report.create("demo", "data/day21-index.db",
                        "structural", 5, 400, "config/day29/rag-eval.json", List.of(variant))
                .withResults(List.of(failed), List.of(summary))
                .withFinished(Instant.now().toString())
                .withStatus(Day29Report.FAILED, "сбой модели");
        Path file = root.resolve("bench-demo.json");
        new Day29ReportStore().save(report, file);
        Day29Report loaded = new Day29ReportStore().load(file);
        require(Day29Report.FAILED.equals(loaded.status()), "partial.status");
        require("сбой модели".equals(loaded.error()), "partial.error");
        require(loaded.recommendation() == null, "partial.recommendation");
        require(loaded.memoryChoice() == null, "partial.memoryChoice");
        require(loaded.summary().get(0).failed(), "partial.summary.failed");
        require(loaded.summary().get(0).error() != null, "partial.summary.error");
        require(!loaded.results().get(0).errors().isEmpty(),
                "partial.results[0].errors пуст");
        require(noTemps(file.getParent()), "partial: остались temp-файлы");
    }

    private static Day29Result result(String variantId, String questionId,
                                      boolean correct, int promptTokens,
                                      int completionTokens, double tps) {
        return new Day29Result(variantId, questionId, 0, correct, correct, true,
                false, "ответ", promptTokens, completionTokens, 9663676416L,
                10737418240L, 0, 420, tps, 6000, 3, 5, true, null,
                correct ? List.of() : List.of("invalid"));
    }

    private static boolean noTemps(Path dir) throws Exception {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.noneMatch(path -> path.getFileName().toString().contains(".tmp-"));
        }
    }

    private static void deleteRecursively(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
