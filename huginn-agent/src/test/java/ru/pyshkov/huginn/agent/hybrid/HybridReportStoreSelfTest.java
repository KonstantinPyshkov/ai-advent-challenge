package ru.pyshkov.huginn.agent.hybrid;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Самотест атомарного хранилища отчёта Дня 30. */
public final class HybridReportStoreSelfTest {

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day30-report");
        try {
            completed(root);
            partial(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("HybridReportStoreSelfTest OK");
    }

    private static void completed(Path root) throws Exception {
        HybridOutcome local = new HybridOutcome("simple-1", "simple",
                HybridExpect.LOCAL_OR_CLOUD, HybridOutcome.LOCAL,
                HybridRouter.LOCAL_FIRST, true, true, "OK", "391", 100, 18, 3, 0.0,
                0.0001, 41, 14, 1, true, null);
        HybridOutcome cloud = new HybridOutcome("long-1", "long", HybridExpect.CLOUD,
                HybridOutcome.CLOUD, HybridRouter.LONG_CONTEXT, false, false, "OK",
                "12", 2400, 11_000, 2, 0.0003, 0.0003, 33_000, 11_000, 0, true, null);
        List<HybridReport.Result> results = List.of(
                new HybridReport.Result(local.queryId(), local.category(),
                        local.expectedRoute(), local.route(), local.reason(),
                        local.localAttempt(), local.localValid(), local.validationCode(),
                        local.latencyMs(), local.promptTokens(), local.completionTokens(),
                        local.costRub(), local.allCloudRub(), local.localPromptChars(),
                        local.localPromptTokens(), local.localAnswerTokens(),
                        local.cloudAvailable(), local.answerChars(), null),
                new HybridReport.Result(cloud.queryId(), cloud.category(),
                        cloud.expectedRoute(), cloud.route(), cloud.reason(),
                        cloud.localAttempt(), cloud.localValid(), cloud.validationCode(),
                        cloud.latencyMs(), cloud.promptTokens(), cloud.completionTokens(),
                        cloud.costRub(), cloud.allCloudRub(), cloud.localPromptChars(),
                        cloud.localPromptTokens(), cloud.localAnswerTokens(),
                        cloud.cloudAvailable(), cloud.answerChars(), null));
        HybridReport.Summary summary = HybridCost.summarize(List.of(local, cloud), 20);
        HybridReport report = HybridReport.create("run", "2026-12-14T10:00:00Z",
                        "qwen3.5:9b-mlx", "deepseek-flash", 8192, 400, 900,
                        HybridCost.DEFAULT_USD_RUB, true)
                .withResults(results, summary)
                .withStatus(HybridReport.COMPLETED, "2026-12-14T10:03:00Z")
                .withOffline(List.of(new HybridReport.Offline("offline-1", "LOCAL",
                        "OFFLINE", true, 3900, 3)));
        Path file = root.resolve("sub/hybrid-run.json");
        HybridReportStore store = new HybridReportStore();
        store.save(report, file);
        require(Files.isRegularFile(file), "отчёт не создан");
        require(noTemps(file.getParent()), "остались temp-файлы");

        String json = Files.readString(file, StandardCharsets.UTF_8);
        require(!json.contains("test-key-not-a-secret"), "в отчёт попал ключ");
        require(json.contains("\"day\" : 30"), "нет day=30: " + json.substring(0, 40));
        require(json.contains("\"scenario\" : \"run\""), "нет scenario");
        require(json.contains("\"status\" : \"completed\""), "нет completed");
        require(json.contains("\"summary\""), "нет summary");
        require(json.contains("\"offline\""), "нет offline");
        require(json.contains("\"cloudAvailableAtStart\" : true"),
                "нет cloudAvailableAtStart");
        for (String field : List.of("queryId", "expectedRoute", "localAttempt",
                "localValid", "validationCode", "latencyMs", "promptTokens",
                "completionTokens", "costRub", "allCloudRub", "localPromptChars",
                "localPromptTokens", "localAnswerTokens", "cloudAvailable",
                "answerChars", "savedRub", "savedPercent", "keptPromptTokens",
                "keptAnswerTokens", "localSharePercent")) {
            require(json.contains("\"" + field + "\""),
                    "в отчёте нет поля " + field);
        }

        HybridReport loaded = store.load(file);
        require(loaded.day() == HybridReport.VERSION, "loaded.day");
        require("run".equals(loaded.scenario()), "loaded.scenario");
        require(HybridReport.COMPLETED.equals(loaded.status()), "loaded.status");
        require(loaded.results().size() == 2, "loaded.results: "
                + loaded.results().size());
        require(loaded.results().get(0).localValid(), "result[0].localValid");
        require(loaded.results().get(1).route().equals(HybridOutcome.CLOUD),
                "result[1].route");
        require(loaded.summary().total() == 20, "summary.total");
        require(loaded.summary().local() == 1, "summary.local");
        require(loaded.summary().cloud() == 1, "summary.cloud");
        require(loaded.summary().longContext() == 1, "summary.longContext");
        require(loaded.summary().keptChars() > 0, "summary.keptChars");
        require(loaded.offline().size() == 1, "offline.size");
        require("offline-1".equals(loaded.offline().get(0).queryId()),
                "offline.queryId");
        require(loaded.finishedAt() != null, "finishedAt");
    }

    private static void partial(Path root) throws Exception {
        HybridReport report = HybridReport.create("smoke", "2026-12-14T11:00:00Z",
                "qwen3.5:9b-mlx", "deepseek-flash", 8192, 400, 900,
                HybridCost.DEFAULT_USD_RUB, false);
        Path file = root.resolve("smoke/hybrid-smoke.json");
        HybridReportStore store = new HybridReportStore();
        store.save(report, file);
        HybridReport loaded = store.load(file);
        require(HybridReport.RUNNING.equals(loaded.status()), "partial.status");
        require(loaded.finishedAt() == null, "partial.finishedAt");
        require(loaded.results().isEmpty(), "partial.results");
        require(loaded.offline().isEmpty(), "partial.offline");
        require(!loaded.cloudAvailableAtStart(), "partial.cloudAvailableAtStart");
        require(loaded.summary() != null, "partial.summary");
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
