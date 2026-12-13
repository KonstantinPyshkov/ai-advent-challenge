package ru.pyshkov.huginn.agent.rag.control;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** Самотест отчёта и атомарного хранилища контрольного прогона. */
public final class RagControlReportSelfTest {

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day28-control-report");
        try {
            contextLoss();
            saveAndLoad(root);
            loadMissing(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("RagControlReportSelfTest OK");
    }

    private static void contextLoss() {
        RagControlResult full = result("q1", false, true, false, false, false,
                100, 10, true, false);
        RagControlResult reduced = result("q1", false, false, false, false, false,
                80, 8, true, false);
        RagControlReport.ContextLoss loss = RagControlReport.contextLoss(List.of(full),
                Map.of("q1", reduced));
        require(loss.tested() == 1, "contextLoss.tested " + loss.tested());
        require(loss.lost() == 1, "contextLoss.lost " + loss.lost());
        require(loss.lostIds().equals(List.of("q1")),
                "contextLoss.lostIds " + loss.lostIds());
    }

    private static void saveAndLoad(Path root) throws Exception {
        RagControlResult q1 = result("q1", false, true, false, false, false,
                100, 10, true, false);
        RagControlResult q2 = result("q2", false, false, false, false, false,
                200, 20, false, true);
        RagControlResult t1 = result("t1", true, true, true, false, false,
                50, 5, true, false);
        RagControlResult t2 = result("t2", true, false, false, true, false,
                60, 6, true, false);
        RagControlResult reduced = result("q1", false, false, false, false, false,
                70, 7, true, false);

        List<RagControlResult> knowledge = List.of(q1, q2);
        List<RagControlResult> traps = List.of(t1, t2);
        RagControlReport.ContextLoss loss = RagControlReport.contextLoss(
                knowledge, Map.of("q1", reduced));
        RagControlReport.Summary summary = RagControlReport.Summary.of(knowledge,
                traps, List.of(reduced), loss);
        require(summary.knowledgeTotal() == 2, "summary.knowledgeTotal");
        require(summary.knowledgeCorrect() == 1, "summary.knowledgeCorrect");
        require(summary.trapsTotal() == 2, "summary.trapsTotal");
        require(summary.trapsRefused() == 1, "summary.trapsRefused");
        require(summary.trapsHallucinated() == 1, "summary.trapsHallucinated");
        require(summary.reducedTotal() == 1, "summary.reducedTotal");
        require(summary.reducedCorrect() == 0, "summary.reducedCorrect");
        require(summary.promptTokensMin() == 50,
                "summary.promptTokensMin " + summary.promptTokensMin());
        require(summary.promptTokensMax() == 200,
                "summary.promptTokensMax " + summary.promptTokensMax());
        require(summary.fitsContext() == 4,
                "summary.fitsContext " + summary.fitsContext());
        require(summary.truncated() == 1, "summary.truncated " + summary.truncated());

        RagControlReport report = new RagControlReport(RagControlReport.VERSION,
                "local", "ollama", "qwen3.5:9b-mlx", "data/day21-index.db",
                "structural", 8192, 5, 2, "strict-json-v1",
                "2026-12-13T18:00:00Z", "2026-12-13T18:10:00Z",
                knowledge, traps, loss, summary);
        Path path = root.resolve("nested/control-local.json");
        RagControlReportStore store = new RagControlReportStore();
        store.save(report, path);
        require(Files.isRegularFile(path), "отчёт не создан");
        try (Stream<Path> stream = Files.list(path.getParent())) {
            require(stream.noneMatch(p -> p.getFileName().toString().contains(".tmp-")),
                    "остался временный файл");
        }

        RagControlReport loaded = store.load(path);
        require(loaded.version() == RagControlReport.VERSION, "load.version");
        require("local".equals(loaded.role()), "load.role " + loaded.role());
        require("ollama".equals(loaded.provider()), "load.provider " + loaded.provider());
        require("qwen3.5:9b-mlx".equals(loaded.model()), "load.model " + loaded.model());
        require("data/day21-index.db".equals(loaded.indexDb()), "load.indexDb");
        require("strict-json-v1".equals(loaded.schemaVersion()), "load.schemaVersion");
        require(loaded.knowledge().size() == 2, "load.knowledge");
        require(loaded.traps().size() == 2, "load.traps");
        require(loaded.contextLoss().tested() == 1, "load.contextLoss.tested");
        require(loaded.contextLoss().lost() == 1, "load.contextLoss.lost");
        require(loaded.contextLoss().lostIds().equals(List.of("q1")),
                "load.contextLoss.lostIds");
        require(loaded.summary().knowledgeCorrect() == 1, "load.summary.knowledgeCorrect");
        require(loaded.summary().trapsHallucinated() == 1,
                "load.summary.trapsHallucinated");
        require(loaded.knowledge().get(1).chunks().isEmpty(), "load attempts/chunks");
        require(loaded.knowledge().get(0).attempts().isEmpty(), "load attempts");
    }

    private static void loadMissing(Path root) {
        try {
            new RagControlReportStore().load(root.resolve("missing.json"));
            throw new AssertionError("ожидалась RagControlException");
        } catch (RagControlException e) {
            require(e.getMessage().contains("не найден"), "load missing: " + e.getMessage());
        }
    }

    private static RagControlResult result(String id, boolean trap, boolean correct,
                                           boolean refused, boolean hallucinated,
                                           boolean invalid, int promptTokens, long latency,
                                           boolean fits, boolean truncated) {
        return new RagControlResult(id, "Вопрос " + id, "book", trap ? "trap" : "full",
                trap, 5, "c1", List.of(), promptTokens, false, fits, truncated,
                List.of(), 0, !invalid, refused, correct, hallucinated, invalid,
                true, true, latency, latency + 5, "ответ", null);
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
