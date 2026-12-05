package ru.pyshkov.huginn.agent.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.EmbeddingPort;
import ru.pyshkov.huginn.agent.index.IndexedChunk;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Самотест {@link RagSearchComparison}: две стратегии, четыре режима, якоря,
 * попадания и мусор, сводка, победитель, JSON и отказ при несогласованных данных.
 */
public final class RagSearchComparisonSelfTest {

    private static final String STRUCTURAL = RagSearchComparison.STRATEGY_STRUCTURAL;
    private static final String FIXED = RagSearchComparison.STRATEGY_FIXED;
    private static final String STRUCTURAL_COLLECTION = "huginn_structural";
    private static final String FIXED_COLLECTION = "huginn_fixed";
    private static final String REWRITTEN = "collectToolCalls вызовы";
    private static final String ANCHOR_ONE = "collectToolCalls собирает вызовы";
    private static final String ANCHOR_TWO = "huginn/mcp-cbr:0.1.11";
    private static final String ANCHOR_EXACT = "ToolCallRequested несёт ToolCall";
    private static final String ANCHOR_CHUNK_ONE = "s1";
    private static final String ANCHOR_CHUNK_TWO = "s2";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day23-compare");
        try {
            comparesModesAndWritesJson(root);
            anchorNotFoundFails(root);
            duplicateAnchorFails(root);
            chunkMismatchFails(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("RagSearchComparisonSelfTest OK");
    }

    private static void comparesModesAndWritesJson(Path root) throws IOException {
        Fixture fixture = fixture(root.resolve("nested/day23-search-eval.json"));
        List<RagSearchComparison.Progress> progress = new ArrayList<>();

        RagSearchComparison.Report report = fixture.comparison.run(
                mainQuestions(), exactQuestions(), progress::add);

        require(report.questions().size() == 2, "основных строк: " + report.questions().size());
        require(report.exact().questions().size() == 1,
                "точных строк: " + report.exact().questions().size());
        require(fixture.embeddings.requests.size() == 6,
                "эмбеддингов: " + fixture.embeddings.requests.size());
        require(fixture.model.commands.size() == 3,
                "вызовов модели: " + fixture.model.commands.size());
        require(fixture.index.searches == 24,
                "поисков: " + fixture.index.searches);
        require(fixture.index.limits.stream()
                        .allMatch(limit -> limit == RagSearchConfig.DEFAULT_RETRIEVE_TOP_K),
                "лимиты поиска: " + fixture.index.limits);

        RagSearchComparison.QuestionResult first = report.questions().get(0);
        RagSearchComparison.QuestionResult second = report.questions().get(1);
        RagSearchComparison.QuestionResult exact = report.exact().questions().get(0);
        require(REWRITTEN.equals(first.rewritten()), "rewritten: " + first.rewritten());
        require(first.rewrittenChanged(), "rewrittenChanged не выставлен");

        requireCells(first);
        requireCells(second);
        requireCells(exact);

        RagSearchComparison.ModeResult firstVector =
                cell(first, STRUCTURAL, "vector");
        require(firstVector.hit(), "q1 structural vector: промах");
        require(firstVector.expectedRank() == 3,
                "q1 structural vector rank: " + firstVector.expectedRank());
        require(firstVector.junk() == 4, "q1 structural vector junk: " + firstVector.junk());

        RagSearchComparison.ModeResult firstThreshold =
                cell(first, STRUCTURAL, "vector-threshold");
        require(firstThreshold.hit(), "q1 structural threshold: промах");
        require(firstThreshold.expectedRank() == 3,
                "q1 structural threshold rank: " + firstThreshold.expectedRank());
        require(firstThreshold.junk() == 2,
                "q1 structural threshold junk: " + firstThreshold.junk());

        RagSearchComparison.ModeResult secondVector =
                cell(second, STRUCTURAL, "vector");
        require(secondVector.hit(), "q2 structural vector: промах");
        require(secondVector.expectedRank() == 1,
                "q2 structural vector rank: " + secondVector.expectedRank());
        require(secondVector.junk() == 4, "q2 structural vector junk: " + secondVector.junk());

        RagSearchComparison.ModeResult exactVector =
                cell(exact, STRUCTURAL, "vector");
        require(exactVector.hit(), "exact structural vector: промах");
        require(exactVector.expectedRank() == 2,
                "exact structural vector rank: " + exactVector.expectedRank());
        require(exactVector.junk() == 4, "exact structural vector junk: " + exactVector.junk());

        RagSearchComparison.ModeResult exactFixed =
                cell(exact, FIXED, "vector");
        require(!exactFixed.hit(), "exact fixed vector: попадание при отсутствии чанка");
        require(exactFixed.expectedRank() == 0,
                "exact fixed rank: " + exactFixed.expectedRank());
        require(exactFixed.junk() == 3, "exact fixed junk: " + exactFixed.junk());

        require("s3".equals(exact.expected().get(STRUCTURAL)),
                "exact expected structural: " + exact.expected().get(STRUCTURAL));
        require("f3".equals(exact.expected().get(FIXED)),
                "exact expected fixed: " + exact.expected().get(FIXED));

        List<RagSearchComparison.VectorCandidate> vectorOriginal =
                first.vectorOriginal().get(STRUCTURAL);
        require(vectorOriginal.size() == 5,
                "vectorOriginal structural: " + vectorOriginal.size());
        require("s2".equals(vectorOriginal.get(0).chunkId()),
                "vectorOriginal порядок: " + vectorOriginal.get(0));
        require(Math.abs(vectorOriginal.get(0).score() - 0.92) < 1e-9,
                "vectorOriginal score: " + vectorOriginal.get(0).score());
        require(first.vectorOriginal().get(FIXED).size() == 3,
                "vectorOriginal fixed: " + first.vectorOriginal().get(FIXED).size());

        List<RagSearchComparison.VectorCandidate> vectorRewritten =
                first.vectorRewritten().get(STRUCTURAL);
        require(vectorRewritten.size() == 2,
                "vectorRewritten structural: " + vectorRewritten.size());
        require("s6".equals(vectorRewritten.get(0).chunkId()),
                "vectorRewritten порядок: " + vectorRewritten.get(0));
        require(first.vectorRewritten().get(FIXED).size() == 1,
                "vectorRewritten fixed: " + first.vectorRewritten().get(FIXED).size());

        RagSearchComparison.ModeSummary structuralVector =
                report.summary().get(STRUCTURAL).get("vector");
        require(structuralVector.hits() == 2,
                "summary structural vector hits: " + structuralVector.hits());
        require(structuralVector.avgJunk() == 4.0,
                "summary structural vector avgJunk: " + structuralVector.avgJunk());
        require(report.summary().get(FIXED).get("vector").hits() == 1,
                "summary fixed vector hits: " + report.summary().get(FIXED).get("vector").hits());
        checkSummary(report.questions(), report.summary());
        require("structural".equals(report.winner()), "winner: " + report.winner());
        require(!report.exact().summary().isEmpty(), "exact summary пуст");
        checkSummary(report.exact().questions(), report.exact().summary());

        require(progress.size() == 3, "событий прогресса: " + progress.size());
        for (int index = 0; index < progress.size(); index++) {
            RagSearchComparison.Progress event = progress.get(index);
            require(event.index() == index + 1, "progress.index: " + event.index());
            require(event.total() == 3, "progress.total: " + event.total());
            require(RagSearchComparison.PHASE_QUESTION.equals(event.phase()),
                    "progress.phase: " + event.phase());
        }
        require("q1".equals(progress.get(0).questionId()), "progress q1");
        require("q2".equals(progress.get(1).questionId()), "progress q2");
        require("x1".equals(progress.get(2).questionId()), "progress x1");

        checkJson(fixture.results());
    }

    private static void requireCells(RagSearchComparison.QuestionResult question) {
        require(question.results().size() == 2,
                "стратегий в results: " + question.results().size());
        int cells = 0;
        for (String strategy : List.of(STRUCTURAL, FIXED)) {
            String expectedChunk = question.expected().get(strategy);
            require(expectedChunk != null && !expectedChunk.isBlank(),
                    "нет ожидаемого чанка для " + strategy);
            Map<String, RagSearchComparison.ModeResult> modes = question.results().get(strategy);
            require(modes != null && modes.size() == 4,
                    "режимов в " + strategy + ": " + (modes == null ? null : modes.size()));
            for (RagSearchComparison.ModeResult result : modes.values()) {
                cells++;
                boolean expectedHit = result.expectedRank() > 0;
                require(result.hit() == expectedHit,
                        "hit/expectedRank не сходятся: " + result);
                require(result.junk() == result.contextIds().size()
                                - (result.hit() ? 1 : 0),
                        "junk не сходится: " + result);
                require(result.expectedRank() <= result.contextIds().size(),
                        "rank больше контекста: " + result);
                require(result.scores().size() == result.contextIds().size(),
                        "scores не совпадают с contextIds: " + result);
                if (result.hit()) {
                    require(expectedChunk.equals(
                                    result.contextIds().get(result.expectedRank() - 1)),
                            "hit не на ожидаемом чанке: " + result);
                }
            }
        }
        require(cells == 8, "ячеек на вопрос: " + cells);
    }

    private static void checkSummary(List<RagSearchComparison.QuestionResult> questions,
                                     Map<String, Map<String, RagSearchComparison.ModeSummary>> summary) {
        for (String strategy : List.of(STRUCTURAL, FIXED)) {
            for (String mode : modeIds()) {
                int hits = 0;
                double junk = 0;
                double context = 0;
                double vectorFound = 0;
                double vectorPassed = 0;
                double lexicalFound = 0;
                double fused = 0;
                for (RagSearchComparison.QuestionResult question : questions) {
                    RagSearchComparison.ModeResult result =
                            question.results().get(strategy).get(mode);
                    if (result.hit()) {
                        hits++;
                    }
                    junk += result.junk();
                    context += result.contextIds().size();
                    vectorFound += result.vectorFound();
                    vectorPassed += result.vectorPassed();
                    lexicalFound += result.lexicalFound();
                    fused += result.fused();
                }
                int count = questions.size();
                RagSearchComparison.ModeSummary actual = summary.get(strategy).get(mode);
                require(actual != null, "нет сводки " + strategy + "/" + mode);
                require(actual.hits() == hits, "summary.hits " + strategy + "/" + mode
                        + ": " + actual.hits() + " != " + hits);
                require(actual.avgJunk() == average(junk, count), "summary.avgJunk "
                        + strategy + "/" + mode + ": " + actual.avgJunk());
                require(actual.avgContext() == average(context, count), "summary.avgContext "
                        + strategy + "/" + mode + ": " + actual.avgContext());
                require(actual.avgVectorFound() == average(vectorFound, count),
                        "summary.avgVectorFound " + strategy + "/" + mode);
                require(actual.avgVectorPassed() == average(vectorPassed, count),
                        "summary.avgVectorPassed " + strategy + "/" + mode);
                require(actual.avgLexicalFound() == average(lexicalFound, count),
                        "summary.avgLexicalFound " + strategy + "/" + mode);
                require(actual.avgFused() == average(fused, count),
                        "summary.avgFused " + strategy + "/" + mode);
            }
        }
    }

    private static void checkJson(Path results) throws IOException {
        require(Files.exists(results), "JSON не записан: " + results);
        JsonNode root = MAPPER.readTree(results.toFile());
        require(root.has("summary"), "JSON без summary");
        require(root.has("exact"), "JSON без exact");
        require(root.has("winner"), "JSON без winner");
        require("structural".equals(root.get("winner").asText()),
                "JSON winner: " + root.get("winner").asText());
        require(!root.get("generatedAt").asText().isBlank(), "JSON без generatedAt");
        require(root.get("modes").size() == 4, "JSON modes: " + root.get("modes"));
        require(root.get("indexes").size() == 2, "JSON indexes: " + root.get("indexes"));
        require(root.get("indexes").get(0).get("chunks").asInt() == 6,
                "JSON chunks structural: " + root.get("indexes").get(0));
        require(root.get("indexes").get(1).get("chunks").asInt() == 6,
                "JSON chunks fixed: " + root.get("indexes").get(1));
        require(root.get("questions").size() == 2,
                "JSON questions: " + root.get("questions").size());
        require(root.get("exact").get("questions").size() == 1,
                "JSON exact.questions: " + root.get("exact").get("questions").size());
        require(root.get("exact").get("summary").isObject(),
                "JSON exact.summary не объект");

        JsonNode first = root.get("questions").get(0);
        require(first.get("rewrittenChanged").asBoolean(), "JSON rewrittenChanged");
        require(first.get("vectorOriginal").get(STRUCTURAL).size() == 5,
                "JSON vectorOriginal structural");
        require(first.get("vectorRewritten").get(STRUCTURAL).size() == 2,
                "JSON vectorRewritten structural");
        JsonNode vector = first.get("results").get(STRUCTURAL).get("vector");
        require(vector.get("hit").asBoolean(), "JSON hit");
        require(vector.get("expectedRank").asInt() == 3,
                "JSON expectedRank: " + vector.get("expectedRank"));
        require(vector.get("junk").asInt() == 4, "JSON junk: " + vector.get("junk"));
        require(vector.get("contextIds").size() == 5, "JSON contextIds");
        require(vector.get("scores").size() == 5, "JSON scores");
        // После Дня 23 V4 сохраняет точные токены вопроса (huginn/mcp-cbr),
        // поэтому версия 0.1.11 находится и в full, в отличие от старого прогона.
        require(root.get("questions").get(1).get("results").get(STRUCTURAL)
                        .get("full").get("hit").asBoolean(),
                "JSON full miss q2");
    }

    private static void anchorNotFoundFails(Path root) {
        Fixture fixture = fixture(root.resolve("missing.json"));
        fixture.store.chunks.put(STRUCTURAL, List.of(
                indexed(STRUCTURAL, "s2", "Версия образа huginn/mcp-cbr:0.1.11."),
                indexed(STRUCTURAL, "s3", "Событие ToolCallRequested несёт ToolCall call.")));

        RagEvalException error = expectRagEval(() -> fixture.comparison.run(
                List.of(mainQuestions().get(0)), List.of(), null));
        require(error.getMessage().contains("q1"), "сообщение без id: " + error.getMessage());
        require(error.getMessage().contains(STRUCTURAL),
                "сообщение без стратегии: " + error.getMessage());
        require(error.getMessage().contains(" 0 "),
                "сообщение без числа совпадений: " + error.getMessage());
    }

    private static void duplicateAnchorFails(Path root) {
        Fixture fixture = fixture(root.resolve("duplicate.json"));
        List<IndexedChunk> chunks = new ArrayList<>(fixture.store.chunks.get(STRUCTURAL));
        chunks.add(indexed(STRUCTURAL, "s9",
                "Дубль: collectToolCalls собирает вызовы инструментов."));
        fixture.store.chunks.put(STRUCTURAL, List.copyOf(chunks));

        RagEvalException error = expectRagEval(() -> fixture.comparison.run(
                List.of(mainQuestions().get(0)), List.of(), null));
        require(error.getMessage().contains("q1"), "сообщение без id: " + error.getMessage());
        require(error.getMessage().contains(STRUCTURAL),
                "сообщение без стратегии: " + error.getMessage());
        require(error.getMessage().contains(" 2 "),
                "сообщение без числа совпадений: " + error.getMessage());
    }

    private static void chunkMismatchFails(Path root) {
        Fixture fixture = fixture(root.resolve("mismatch.json"));
        RagEvalQuestion broken = new RagEvalQuestion("q1", "Как работает collectToolCalls?",
                "data/documents/a.md", "s2", ANCHOR_ONE, "Ожидание", List.of());

        RagEvalException error = expectRagEval(() -> fixture.comparison.run(
                List.of(broken), List.of(), null));
        require(error.getMessage().contains("не согласованы"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("s1"), "сообщение без чанка якоря: "
                + error.getMessage());
        require(error.getMessage().contains("s2"), "сообщение без ожидаемого чанка: "
                + error.getMessage());
    }

    private static List<String> modeIds() {
        return List.of("vector", "vector-threshold", "vector-lexical", "full");
    }

    private static RagSearchComparison.ModeResult cell(
            RagSearchComparison.QuestionResult question, String strategy, String mode) {
        RagSearchComparison.ModeResult result = question.results().get(strategy).get(mode);
        require(result != null, "нет ячейки " + strategy + "/" + mode);
        return result;
    }

    private static double average(double total, int count) {
        if (count <= 0) {
            return 0.0;
        }
        return Math.round(total / count * 10.0) / 10.0;
    }

    private static List<RagEvalQuestion> mainQuestions() {
        return List.of(
                new RagEvalQuestion("q1", "Как работает collectToolCalls?",
                        "data/documents/a.md", ANCHOR_CHUNK_ONE, ANCHOR_ONE,
                        "collectToolCalls собирает вызовы.", List.of()),
                new RagEvalQuestion("q2", "Какая версия huginn/mcp-cbr?",
                        "data/documents/a.md", ANCHOR_CHUNK_TWO, ANCHOR_TWO,
                        "Версия 0.1.11.", List.of()));
    }

    private static List<RagExactQuestion> exactQuestions() {
        return List.of(new RagExactQuestion("x1", "Какое событие несёт ToolCall?",
                "data/documents/a.md", ANCHOR_EXACT, "ToolCallRequested несёт ToolCall call."));
    }

    private static Fixture fixture(Path results) {
        FakeStore store = store();
        FakeEmbeddings embeddings = new FakeEmbeddings();
        FakeIndex index = new FakeIndex(store);
        FakeModel model = new FakeModel();
        RagSearchConfig config = RagSearchConfig.defaults();
        RagService rag = new RagService(embeddings, index, STRUCTURAL_COLLECTION, config.topK());
        LexicalIndexProvider lexical = new LexicalIndexProvider(store);
        QueryRewriter rewriter = new QueryRewriter(model, Duration.ofSeconds(2), 60);
        RagSearchPipeline pipeline = new RagSearchPipeline(rag, lexical, rewriter, config);
        RagSearchComparison comparison = new RagSearchComparison(pipeline, store, config,
                STRUCTURAL_COLLECTION, FIXED_COLLECTION, results);
        return new Fixture(store, embeddings, index, model, comparison, results);
    }

    private static FakeStore store() {
        FakeStore store = new FakeStore();
        store.chunks.put(STRUCTURAL, List.of(
                indexed(STRUCTURAL, "s1",
                        "Метод collectToolCalls собирает вызовы инструментов из ответа модели."),
                indexed(STRUCTURAL, "s2",
                        "Версия образа huginn/mcp-cbr:0.1.11 указана в README."),
                indexed(STRUCTURAL, "s3", "Событие ToolCallRequested несёт ToolCall call."),
                indexed(STRUCTURAL, "s4", "Нерелевантный текст про погоду."),
                indexed(STRUCTURAL, "s5", "Ещё один посторонний текст."),
                indexed(STRUCTURAL, "s6", "Переформулированный запрос про инструменты.")));
        store.chunks.put(FIXED, List.of(
                indexed(FIXED, "f1", "Fixed collectToolCalls собирает вызовы инструментов."),
                indexed(FIXED, "f2", "Fixed версия huginn/mcp-cbr:0.1.11."),
                indexed(FIXED, "f3", "Fixed ToolCallRequested несёт ToolCall call."),
                indexed(FIXED, "f4", "Fixed нерелевантный текст."),
                indexed(FIXED, "f5", "Fixed ещё один посторонний текст."),
                indexed(FIXED, "f6", "Fixed переформулированный запрос про инструменты.")));
        return store;
    }

    private static IndexedChunk indexed(String strategy, String chunkId, String text) {
        return new IndexedChunk(strategy, "data/documents/a.md", "a.md", "Раздел",
                chunkId, 0, text, text.length());
    }

    private static ScoredChunk scored(FakeStore store, String strategy, String chunkId,
                                      double score) {
        IndexedChunk chunk = store.find(strategy, chunkId);
        return new ScoredChunk(chunk.chunkId(), strategy, chunk.source(), chunk.title(),
                chunk.section(), chunk.text(), score);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static RagEvalException expectRagEval(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидалась RagEvalException");
        } catch (RagEvalException e) {
            return e;
        }
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private record Fixture(FakeStore store,
                           FakeEmbeddings embeddings,
                           FakeIndex index,
                           FakeModel model,
                           RagSearchComparison comparison,
                           Path results) {
    }

    private static final class FakeStore implements DocumentIndexStore {

        final Map<String, List<IndexedChunk>> chunks = new LinkedHashMap<>();

        IndexedChunk find(String strategy, String chunkId) {
            return chunks.getOrDefault(strategy, List.of()).stream()
                    .filter(chunk -> chunk.chunkId().equals(chunkId))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("нет чанка " + chunkId));
        }

        @Override
        public void replaceStrategy(String strategy, List<IndexedChunk> chunks,
                                    List<float[]> vectors, String model, int dim) {
            throw new UnsupportedOperationException("read-only store");
        }

        @Override
        public List<IndexedChunk> readChunks(String strategy) {
            return chunks.getOrDefault(strategy, List.of());
        }

        @Override
        public List<float[]> readVectors(String strategy) {
            return List.of();
        }

        @Override
        public StrategyMeta meta(String strategy) {
            return null;
        }

        @Override
        public boolean hasStrategy(String strategy) {
            return chunks.containsKey(strategy);
        }
    }

    private static final class FakeEmbeddings implements EmbeddingPort {

        final List<List<String>> requests = new ArrayList<>();

        @Override
        public String model() {
            return "fake-embed";
        }

        @Override
        public int dimension() {
            return 3;
        }

        @Override
        public List<float[]> embed(List<String> texts) {
            requests.add(List.copyOf(texts));
            String text = texts.isEmpty() ? "" : texts.get(0);
            return List.of(REWRITTEN.equals(text)
                    ? new float[]{0.0f, 1.0f, 0.0f}
                    : new float[]{1.0f, 0.0f, 0.0f});
        }
    }

    private static final class FakeIndex implements VectorIndexPort {

        private final FakeStore store;
        final List<Integer> limits = new ArrayList<>();
        int searches;
        List<ScoredChunk> structuralOriginal = List.of();
        List<ScoredChunk> structuralRewritten = List.of();
        List<ScoredChunk> fixedOriginal = List.of();
        List<ScoredChunk> fixedRewritten = List.of();

        FakeIndex(FakeStore store) {
            this.store = store;
            structuralOriginal = List.of(
                    scored(store, STRUCTURAL, "s2", 0.92),
                    scored(store, STRUCTURAL, "s3", 0.80),
                    scored(store, STRUCTURAL, "s1", 0.70),
                    scored(store, STRUCTURAL, "s4", 0.30),
                    scored(store, STRUCTURAL, "s5", 0.10));
            structuralRewritten = List.of(
                    scored(store, STRUCTURAL, "s6", 0.89),
                    scored(store, STRUCTURAL, "s3", 0.50));
            fixedOriginal = List.of(
                    scored(store, FIXED, "f1", 0.66),
                    scored(store, FIXED, "f4", 0.40),
                    scored(store, FIXED, "f5", 0.20));
            fixedRewritten = List.of(scored(store, FIXED, "f6", 0.80));
        }

        @Override
        public void ensureCollection(String collection, int dim) {
        }

        @Override
        public void recreateCollection(String collection, int dim) {
        }

        @Override
        public void upsert(String collection, List<VectorPoint> points) {
        }

        @Override
        public List<ScoredChunk> search(String collection, float[] vector, int topK) {
            searches++;
            limits.add(topK);
            boolean rewritten = vector.length > 0 && vector[0] == 0.0f;
            List<ScoredChunk> found;
            if (STRUCTURAL_COLLECTION.equals(collection)) {
                found = rewritten ? structuralRewritten : structuralOriginal;
            } else if (FIXED_COLLECTION.equals(collection)) {
                found = rewritten ? fixedRewritten : fixedOriginal;
            } else {
                found = List.of();
            }
            return found.size() > topK ? found.subList(0, topK) : found;
        }

        @Override
        public int pointsCount(String collection) {
            return store.chunks.getOrDefault(collection, List.of()).size();
        }

        @Override
        public boolean healthy() {
            return true;
        }
    }

    private static final class FakeModel implements ModelPort {

        final List<ChatCommand> commands = new ArrayList<>();

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            commands.add(command);
            return new ChatResult(REWRITTEN, List.of(), "stop", null);
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            return chat(command);
        }
    }
}
