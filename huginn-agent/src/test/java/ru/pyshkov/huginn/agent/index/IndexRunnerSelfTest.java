package ru.pyshkov.huginn.agent.index;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

/**
 * Сквозной самотест раннера на временном корпусе: обе стратегии, временная БД
 * и фейковый {@link EmbeddingPort} без сети.
 */
public final class IndexRunnerSelfTest {

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day21-runner");
        try {
            run(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("IndexRunnerSelfTest OK");
    }

    private static void run(Path root) throws Exception {
        Path corpus = root.resolve("corpus");
        Files.createDirectories(corpus);
        Files.writeString(corpus.resolve("a.md"),
                "# Раздел\n\nПервый абзац. Второй абзац.\n\n## Ещё\n\n• один\n• два\n");
        Files.writeString(corpus.resolve("b.md"),
                "# Второй документ\n\nТекст второго документа.\n");
        Files.writeString(corpus.resolve("Sample.java"),
                "package ru.test;\n\nfinal class Sample {\n    void run() {\n"
                        + "        System.out.println(\"ok\");\n    }\n}\n");
        String db = root.resolve("index.db").toString();
        SqliteDocumentIndexStore store = new SqliteDocumentIndexStore(db);
        FakePort port = new FakePort();
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(log, true, StandardCharsets.UTF_8);
        IndexRunner runner = new IndexRunner(corpus, db, store, port, 1000, 1000, out);

        IndexRunner.Report first = runner.run();
        require(first.strategies().size() == 2, "стратегий: " + first.strategies().size());
        require(store.hasStrategy("fixed"), "fixed не сохранена");
        require(store.hasStrategy("structural"), "structural не сохранена");
        for (IndexRunner.StrategyReport report : first.strategies()) {
            List<IndexedChunk> saved = store.readChunks(report.name());
            List<float[]> vectors = store.readVectors(report.name());
            require(saved.size() == report.chunks(),
                    report.name() + ": чанков " + saved.size() + " вместо " + report.chunks());
            require(vectors.size() == saved.size(),
                    report.name() + ": векторов " + vectors.size());
            require(!saved.isEmpty(), report.name() + ": нет чанков");
            for (IndexedChunk chunk : saved) {
                require(chunk.source() != null && !chunk.source().isBlank(),
                        report.name() + ": пустой source");
                require(chunk.title() != null && !chunk.title().isBlank(),
                        report.name() + ": пустой title");
                require(chunk.section() != null, report.name() + ": null section");
                require(chunk.chunkId() != null && !chunk.chunkId().isBlank(),
                        report.name() + ": пустой chunk_id");
                require(chunk.chars() == chunk.text().length(),
                        report.name() + ": chars не совпадает с текстом");
            }
            DocumentIndexStore.StrategyMeta meta = store.meta(report.name());
            require(meta != null && meta.chunks() == saved.size(),
                    report.name() + ": метаданные не совпадают");
        }

        JsonNode json = new ObjectMapper().readTree(DocumentIndexCli.toJson(first));
        require(json.hasNonNull("generatedAt"), "JSON: нет generatedAt");
        JsonNode corpusNode = json.get("corpus");
        require(corpusNode.get("dir").asText().equals(corpus.toString()),
                "JSON: неверный dir");
        require(corpusNode.get("files").size() == 3, "JSON: неверный список файлов");
        require(corpusNode.get("totalChars").asInt() > 0, "JSON: totalChars");
        require(json.get("embedding").get("model").asText().equals("fake-embed"),
                "JSON: model");
        require(json.get("embedding").get("dim").asInt() == 4, "JSON: dim");
        require(json.get("db").asText().equals(db), "JSON: db");
        JsonNode strategies = json.get("strategies");
        require(strategies.size() == 2, "JSON: стратегии");
        List<String> buckets = List.of("lt300", "c300-599", "c600-899",
                "c900-1199", "c1200-1499", "ge1500");
        for (JsonNode strategy : strategies) {
            int chunks = strategy.get("chunks").asInt();
            require(chunks > 0, "JSON: нет чанков");
            require(strategy.get("chars").get("min").asInt() >= 0, "JSON: chars.min");
            require(strategy.get("chars").get("p95").asInt()
                    >= strategy.get("chars").get("p50").asInt(), "JSON: p50/p95");
            int sum = 0;
            for (String bucket : buckets) {
                sum += strategy.get("histogram").get(bucket).asInt();
            }
            require(sum == chunks, "JSON: сумма гистограммы " + sum + " вместо " + chunks);
            require(strategy.get("breaks").has("sentence"), "JSON: нет breaks.sentence");
            require(strategy.get("withoutContext").isInt(), "JSON: withoutContext");
        }
        require(json.hasNonNull("conclusion"), "JSON: нет conclusion");

        int fixedBefore = store.readChunks("fixed").size();
        Files.delete(corpus.resolve("b.md"));
        IndexRunner.Report second = new IndexRunner(corpus, db, store, port, 1000, 1000, out).run();
        int fixedAfter = store.readChunks("fixed").size();
        require(fixedAfter == second.strategies().get(0).chunks(),
                "повторный прогон: чанков " + fixedAfter);
        require(fixedAfter < fixedBefore, "повторный прогон не заменил стратегию: "
                + fixedBefore + " -> " + fixedAfter);
        require(store.meta("fixed").chunks() == fixedAfter, "метаданные после повтора");
        require(store.readChunks("structural").size()
                == second.strategies().get(1).chunks(), "structural после повтора");
    }

    private static final class FakePort implements EmbeddingPort {

        @Override
        public String model() {
            return "fake-embed";
        }

        @Override
        public int dimension() {
            return 4;
        }

        @Override
        public List<float[]> embed(List<String> texts) {
            return texts.stream()
                    .map(text -> new float[]{text.length(), 1.0f, 2.0f, 3.0f})
                    .toList();
        }
    }

    private static void deleteRecursively(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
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
