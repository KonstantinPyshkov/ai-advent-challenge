package ru.pyshkov.huginn.agent.rag;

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

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Самотест {@link RagSearchPipeline}: четыре режима, порог, RRF, переформулировка,
 * кандидаты и сходимость статистики.
 */
public final class RagSearchPipelineSelfTest {

    private static final String QUESTION = "Как работает collectToolCalls?";
    private static final String REWRITTEN = "collectToolCalls вызовы инструментов";
    private static final String STRATEGY = "structural";
    private static final String COLLECTION = "huginn_structural";

    public static void main(String[] args) {
        vectorModeUsesAllRetrieved();
        thresholdModeDropsCandidates();
        lexicalModeFusesAndAddsChunk();
        fullModeUsesRewrittenQuery();
        rewritePreservesExactTokens();
        fullLexicalUsesOriginalQuestion();
        exactMatchBonusPrioritizesLexicalHit();
        prepareEmbedsOnce();
        prepareExactUsesOneLine();
        emptyResultIsAllowed();
        System.out.println("RagSearchPipelineSelfTest OK");
    }

    private static void vectorModeUsesAllRetrieved() {
        Fixture fixture = fixture();
        RagSearchPipeline.PreparedQuery prepared = fixture.pipeline.prepare(QUESTION, false);
        int embedsBefore = fixture.embeddings.requests.size();

        RagSearchPipeline.SearchResult result = fixture.pipeline.search(
                prepared, SearchMode.VECTOR, STRATEGY, COLLECTION);
        require(fixture.embeddings.requests.size() == embedsBefore,
                "search сделал эмбеддинг");
        require(result.mode() == SearchMode.VECTOR, "режим результата");
        require(result.strategy().equals(STRATEGY), "стратегия результата");
        require(result.rewrittenQuery() == null, "переформулировка без запроса");
        require(ids(result.context()).equals(List.of("c1", "c2", "c3", "c4", "c5")),
                "контекст V1: " + ids(result.context()));
        require(result.context().size() <= fixture.config.topK(),
                "контекст больше topK");
        require(result.candidates().size() == 6,
                "не все векторные кандидаты: " + result.candidates().size());
        require(statusOf(result, "c6").equals(RagSearchPipeline.STATUS_NOT_SELECTED),
                "статус c6: " + statusOf(result, "c6"));
        require(originOf(result, "c3").equals("vector"), "origin c3: " + originOf(result, "c3"));
        requireNoDuplicates(result);
        expectedStats(result.stats(), 6, 6, 0, 0, 6, 5);
        require(result.stats().rewriteChanged() == false, "ложная переформулировка");
        require(result.candidates().get(0).rank() == 1, "rank первого кандидата");
    }

    private static void thresholdModeDropsCandidates() {
        Fixture fixture = fixture();
        RagSearchPipeline.PreparedQuery prepared = fixture.pipeline.prepare(QUESTION, false);
        RagSearchPipeline.SearchResult result = fixture.pipeline.search(
                prepared, SearchMode.VECTOR_THRESHOLD, STRATEGY, COLLECTION);

        require(ids(result.context()).equals(List.of("c1", "c2", "c3")),
                "контекст V2: " + ids(result.context()));
        require(result.candidates().size() == 6,
                "кандидатов V2: " + result.candidates().size());
        for (String dropped : List.of("c4", "c5", "c6")) {
            require(statusOf(result, dropped).equals(RagSearchPipeline.STATUS_BELOW_THRESHOLD),
                    "статус " + dropped + ": " + statusOf(result, dropped));
            require(originOf(result, dropped).equals("vector"),
                    "origin " + dropped + ": " + originOf(result, dropped));
        }
        for (String passed : List.of("c1", "c2", "c3")) {
            require(statusOf(result, passed).equals(RagSearchPipeline.STATUS_CONTEXT),
                    "статус " + passed + ": " + statusOf(result, passed));
        }
        expectedStats(result.stats(), 6, 3, 3, 0, 3, 3);
        requireNoDuplicates(result);
    }

    private static void lexicalModeFusesAndAddsChunk() {
        Fixture fixture = fixture();
        RagSearchPipeline.PreparedQuery prepared = fixture.pipeline.prepare(QUESTION, false);
        RagSearchPipeline.SearchResult result = fixture.pipeline.search(
                prepared, SearchMode.VECTOR_LEXICAL, STRATEGY, COLLECTION);

        List<String> context = ids(result.context());
        require(context.contains("c7"), "лексический чанк не попал в контекст: " + context);
        require(context.contains("c2"), "чанк обоих источников не попал в контекст: " + context);
        require(context.get(0).equals("c2"), "RRF не поднял c2: " + context);
        require(originOf(result, "c2").equals("both"),
                "origin c2: " + originOf(result, "c2"));
        require(originOf(result, "c7").equals("lexical"),
                "origin c7: " + originOf(result, "c7"));
        require(statusOf(result, "c7").equals(RagSearchPipeline.STATUS_CONTEXT),
                "статус c7: " + statusOf(result, "c7"));
        require(statusOf(result, "c4").equals(RagSearchPipeline.STATUS_BELOW_THRESHOLD),
                "статус c4: " + statusOf(result, "c4"));
        require(result.candidates().size() == 7,
                "кандидатов V3: " + result.candidates().size());
        expectedStats(result.stats(), 6, 3, 3, 2, 4, 4);
        requireNoDuplicates(result);
        require(result.stats().context() == result.context().size(), "stats.context");
    }

    private static void fullModeUsesRewrittenQuery() {
        Fixture fixture = fixture();
        RagSearchPipeline.PreparedQuery prepared = fixture.pipeline.prepare(QUESTION, true);
        require(prepared.rewriteChanged(), "переформулировка не отмечена");
        require(REWRITTEN.equals(prepared.query()), "запрос: " + prepared.query());
        require(prepared.rewriteError() == null, "ошибка: " + prepared.rewriteError());
        require(fixture.embeddings.requests.size() == 1, "эмбеддингов: "
                + fixture.embeddings.requests.size());
        require(fixture.embeddings.requests.get(0).equals(List.of(REWRITTEN)),
                "эмбеддинг по исходному вопросу: " + fixture.embeddings.requests.get(0));

        RagSearchPipeline.SearchResult result = fixture.pipeline.search(
                prepared, SearchMode.FULL, STRATEGY, COLLECTION);
        require(REWRITTEN.equals(result.rewrittenQuery()),
                "rewrittenQuery: " + result.rewrittenQuery());
        require(result.stats().rewriteChanged(), "stats.rewriteChanged");
        require(result.stats().rewriteError() == null, "stats.rewriteError");
        require(ids(result.context()).contains("c7"), "лексика в V4 не сработала");
        require(result.candidates().size() <= 40, "кандидатов больше 40");
    }

    private static void rewritePreservesExactTokens() {
        Fixture fixture = fixture();
        String question = "Как в запросе Ollama передаются tool_calls и версия 0.1.11?";
        fixture.model.answer = "Ollama запрос передача";

        RagSearchPipeline.PreparedQuery prepared = fixture.pipeline.prepare(question, true);
        require(prepared.rewriteChanged(), "изменение не отмечено");
        require(prepared.query().contains("tool_calls"),
                "tool_calls потерян: " + prepared.query());
        require(prepared.query().contains("0.1.11"),
                "версия потеряна: " + prepared.query());
        require(prepared.query().startsWith("Ollama запрос передача"),
                "база переформулировки изменена: " + prepared.query());
        require(fixture.embeddings.requests.get(0).get(0).equals(prepared.query()),
                "эмбеддинг не по запросу с токенами");
        require(count(prepared.query(), "tool_calls") == 1,
                "tool_calls задублирован: " + prepared.query());
        require(count(prepared.query(), "0.1.11") == 1,
                "версия задублирована: " + prepared.query());

        RagSearchPipeline.PreparedQuery again = fixture.pipeline.prepare(question, true);
        require(again.query().equals(prepared.query()),
                "повторный prepare изменил запрос: " + again.query());
        require(count(again.query(), "tool_calls") == 1, "дубликат при повторе");

        fixture.model.failure = new IllegalStateException("модель недоступна");
        RagSearchPipeline.PreparedQuery failed = fixture.pipeline.prepare(question, true);
        require(failed.query().equals(question), "fallback изменён: " + failed.query());
        require(!failed.rewriteChanged(), "fallback отмечен как изменение");
        require(failed.rewriteError() != null, "нет причины fallback");

        fixture.model.failure = null;
        fixture.model.answer = "устройство крепости";
        RagSearchPipeline.PreparedQuery russian = fixture.pipeline.prepare(
                "Как устроена крепость?", true);
        require(russian.query().equals("устройство крепости"),
                "запрос без латиницы изменён: " + russian.query());
    }

    private static void fullLexicalUsesOriginalQuestion() {
        Fixture fixture = fixture();
        fixture.store.chunks.put(STRATEGY, List.of(
                indexed("c9", "Поле tool_calls описано в документации адаптера.")));
        fixture.model.answer = "Ollama запрос передача";
        String question = "Как в запросе Ollama передаются tool_calls?";

        RagSearchPipeline.PreparedQuery prepared = fixture.pipeline.prepare(question, true);
        require(prepared.query().contains("tool_calls"),
                "точный токен не сохранён: " + prepared.query());
        require(prepared.query().startsWith("Ollama запрос передача"),
                "векторный запрос: " + prepared.query());
        require(fixture.embeddings.requests.get(0).get(0).equals(prepared.query()),
                "эмбеддинг не по переформулированному запросу");

        RagSearchPipeline.SearchResult full = fixture.pipeline.search(
                prepared, SearchMode.FULL, STRATEGY, COLLECTION);
        require(full.stats().lexicalFound() > 0,
                "full: лексика по исходному вопросу не сработала, lexicalFound="
                        + full.stats().lexicalFound());
        require(originOf(full, "c9").equals("lexical"),
                "full: origin c9=" + originOf(full, "c9"));

        RagSearchPipeline.SearchResult lexical = fixture.pipeline.search(
                prepared, SearchMode.VECTOR_LEXICAL, STRATEGY, COLLECTION);
        require(lexical.stats().lexicalFound() == full.stats().lexicalFound(),
                "vector-lexical и full находят разную лексику: "
                        + lexical.stats().lexicalFound() + " != "
                        + full.stats().lexicalFound());

        // Контракт search: лексика смотрит на original, даже если query его потерял.
        RagSearchPipeline.PreparedQuery withoutToken = new RagSearchPipeline.PreparedQuery(
                question, "Ollama запрос передача", prepared.vector(), true, null);
        RagSearchPipeline.SearchResult direct = fixture.pipeline.search(
                withoutToken, SearchMode.FULL, STRATEGY, COLLECTION);
        require(direct.stats().lexicalFound() > 0,
                "search ищет лексику не по original: lexicalFound="
                        + direct.stats().lexicalFound());
    }

    private static void exactMatchBonusPrioritizesLexicalHit() {
        Fixture fixture = fixture();
        fixture.index.result = List.of(
                scored("v1", 0.95), scored("v2", 0.90), scored("v3", 0.80),
                scored("v4", 0.70), scored("v5", 0.60));
        fixture.store.chunks.put(STRATEGY, List.of(
                indexed("c9", "Поле tool_calls описано в документации адаптера.")));
        fixture.model.answer = "Ollama запрос передача";

        RagSearchPipeline.PreparedQuery exact = fixture.pipeline.prepare(
                "Где описаны tool_calls?", true);
        RagSearchPipeline.SearchResult full = fixture.pipeline.search(
                exact, SearchMode.FULL, STRATEGY, COLLECTION);
        require(full.stats().lexicalFound() == 1,
                "лексика не нашла точный чанк: " + full.stats().lexicalFound());
        require(full.context().get(0).chunkId().equals("c9"),
                "точный чанк не первый в контексте: " + ids(full.context()));
        String origin = originOf(full, "c9");
        require(origin.equals("lexical") || origin.equals("both"),
                "origin точного чанка: " + origin);
        require(fusedOf(full, "c9") > fusedOf(full, "v1"),
                "бонус не поднял точный чанк: " + fusedOf(full, "c9")
                        + " <= " + fusedOf(full, "v1"));

        fixture.model.answer = "устройство крепости";
        RagSearchPipeline.PreparedQuery plain = fixture.pipeline.prepare(
                "Как устроена крепость?", true);
        RagSearchPipeline.SearchResult plainFull = fixture.pipeline.search(
                plain, SearchMode.FULL, STRATEGY, COLLECTION);
        require(plainFull.stats().lexicalFound() == 0,
                "лексика не пуста без точного токена: " + plainFull.stats().lexicalFound());
        require(ids(plainFull.context()).equals(List.of("v1", "v2", "v3", "v4", "v5")),
                "контекст без точного токена изменился: " + ids(plainFull.context()));
    }

    private static double fusedOf(RagSearchPipeline.SearchResult result, String chunkId) {
        return result.candidates().stream()
                .filter(candidate -> candidate.chunkId().equals(chunkId))
                .map(RagSearchPipeline.SearchCandidate::fusedScore)
                .findFirst()
                .orElseThrow(() -> new AssertionError("нет кандидата " + chunkId));
    }

    private static int count(String text, String token) {
        int total = 0;
        int index = 0;
        while ((index = text.indexOf(token, index)) >= 0) {
            total++;
            index += token.length();
        }
        return total;
    }

    private static void prepareEmbedsOnce() {
        Fixture fixture = fixture();
        fixture.pipeline.prepare(QUESTION, false);
        require(fixture.embeddings.requests.size() == 1, "первый prepare: "
                + fixture.embeddings.requests.size());
        fixture.pipeline.prepare(QUESTION, true);
        require(fixture.embeddings.requests.size() == 2, "второй prepare: "
                + fixture.embeddings.requests.size());
        require(fixture.model.commands.size() == 1, "вызовов модели: "
                + fixture.model.commands.size());

        RagSearchPipeline.PreparedQuery prepared = fixture.pipeline.prepare(QUESTION, false);
        fixture.pipeline.search(prepared, SearchMode.VECTOR, STRATEGY, COLLECTION);
        require(fixture.embeddings.requests.size() == 3, "search сделал эмбеддинг");

        expectIllegal(() -> fixture.pipeline.prepare(" ", false));
        expectIllegal(() -> fixture.pipeline.search(null, SearchMode.VECTOR, STRATEGY, COLLECTION));
        expectIllegal(() -> fixture.pipeline.search(prepared, null, STRATEGY, COLLECTION));
        expectIllegal(() -> fixture.pipeline.search(prepared, SearchMode.VECTOR_LEXICAL, " ",
                COLLECTION));
    }

    private static void prepareExactUsesOneLine() {
        Fixture fixture = fixture();
        String restored = "Как работает collectToolCalls?";
        RagSearchPipeline.PreparedQuery prepared = fixture.pipeline.prepareExact(restored);

        require(restored.equals(prepared.original()), "original=" + prepared.original());
        require(restored.equals(prepared.query()), "query=" + prepared.query());
        require(!prepared.rewriteChanged(), "rewriteChanged=true");
        require(prepared.rewriteError() == null, "rewriteError=" + prepared.rewriteError());
        require(fixture.model.commands.isEmpty(), "модель вызвана: "
                + fixture.model.commands.size());
        require(fixture.embeddings.requests.size() == 1, "эмбеддингов: "
                + fixture.embeddings.requests.size());
        require(fixture.embeddings.requests.get(0).equals(List.of(restored)),
                "эмбеддинг не по восстановленной строке: "
                        + fixture.embeddings.requests.get(0));

        RagSearchPipeline.SearchResult result = fixture.pipeline.search(
                prepared, SearchMode.FULL, STRATEGY, COLLECTION);
        require(result.rewrittenQuery() == null, "появился rewrittenQuery");
        require(!result.stats().rewriteChanged(), "stats.rewriteChanged");
        require(result.stats().lexicalFound() > 0,
                "лексика искала не по той строке: lexicalFound="
                        + result.stats().lexicalFound());

        expectIllegal(() -> fixture.pipeline.prepareExact(" "));
        expectIllegal(() -> fixture.pipeline.prepareExact(null));
    }

    private static void emptyResultIsAllowed() {
        Fixture fixture = fixture();
        fixture.index.result = List.of();
        fixture.store.chunks.put(STRATEGY, List.of());
        fixture.pipeline = fixture.newPipeline();
        RagSearchPipeline.PreparedQuery prepared = fixture.pipeline.prepare(QUESTION, false);

        RagSearchPipeline.SearchResult result = fixture.pipeline.search(
                prepared, SearchMode.FULL, STRATEGY, COLLECTION);
        require(result.context().isEmpty(), "контекст не пуст");
        require(result.candidates().isEmpty(), "кандидаты не пусты");
        expectedStats(result.stats(), 0, 0, 0, 0, 0, 0);
    }

    private static void expectedStats(RagSearchPipeline.SearchStats stats, int vectorFound,
                                      int vectorPassed, int vectorDropped, int lexicalFound,
                                      int fused, int context) {
        require(stats.retrieveTopK() == RagSearchConfig.DEFAULT_RETRIEVE_TOP_K,
                "retrieveTopK: " + stats.retrieveTopK());
        require(stats.topK() == RagSearchConfig.DEFAULT_TOP_K, "topK: " + stats.topK());
        require(stats.threshold() == RagSearchConfig.DEFAULT_SCORE_THRESHOLD,
                "threshold: " + stats.threshold());
        require(stats.vectorFound() == vectorFound, "vectorFound: " + stats.vectorFound());
        require(stats.vectorPassed() == vectorPassed, "vectorPassed: " + stats.vectorPassed());
        require(stats.vectorDropped() == vectorDropped, "vectorDropped: " + stats.vectorDropped());
        require(stats.vectorDropped() == stats.vectorFound() - stats.vectorPassed(),
                "статистика не сходится");
        require(stats.lexicalFound() == lexicalFound, "lexicalFound: " + stats.lexicalFound());
        require(stats.fused() == fused, "fused: " + stats.fused());
        require(stats.context() == context, "context: " + stats.context());
    }

    private static void requireNoDuplicates(RagSearchPipeline.SearchResult result) {
        List<String> candidates = result.candidates().stream()
                .map(RagSearchPipeline.SearchCandidate::chunkId).toList();
        require(candidates.size() == candidates.stream().distinct().count(),
                "дубликаты кандидатов: " + candidates);
        List<String> context = ids(result.context());
        require(context.size() == context.stream().distinct().count(),
                "дубликаты контекста: " + context);
        for (int index = 0; index < result.candidates().size(); index++) {
            require(result.candidates().get(index).rank() == index + 1,
                    "rank кандидата " + index + ": " + result.candidates().get(index).rank());
        }
    }

    private static String statusOf(RagSearchPipeline.SearchResult result, String chunkId) {
        return result.candidates().stream()
                .filter(candidate -> candidate.chunkId().equals(chunkId))
                .map(RagSearchPipeline.SearchCandidate::status)
                .findFirst()
                .orElseThrow(() -> new AssertionError("нет кандидата " + chunkId));
    }

    private static String originOf(RagSearchPipeline.SearchResult result, String chunkId) {
        return result.candidates().stream()
                .filter(candidate -> candidate.chunkId().equals(chunkId))
                .map(RagSearchPipeline.SearchCandidate::origin)
                .findFirst()
                .orElseThrow(() -> new AssertionError("нет кандидата " + chunkId));
    }

    private static List<String> ids(List<ScoredChunk> chunks) {
        return chunks.stream().map(ScoredChunk::chunkId).toList();
    }

    private static void expectIllegal(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидалась IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            require(e.getMessage() != null && !e.getMessage().isBlank(), "пустое сообщение");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static ScoredChunk scored(String chunkId, double score) {
        return new ScoredChunk(chunkId, STRATEGY, "doc.md", "doc.md", "Раздел",
                "Текст чанка " + chunkId, score);
    }

    private static IndexedChunk indexed(String chunkId, String text) {
        return new IndexedChunk(STRATEGY, "doc.md", "doc.md", "Раздел", chunkId, 0,
                text, text.length());
    }

    private static Fixture fixture() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        FakeIndex index = new FakeIndex();
        index.result = List.of(
                scored("c1", 0.90), scored("c2", 0.60), scored("c3", 0.50),
                scored("c4", 0.30), scored("c5", 0.20), scored("c6", 0.10));
        FakeStore store = new FakeStore();
        store.chunks.put(STRATEGY, List.of(
                indexed("c2", "Метод collectToolCalls собирает вызовы."),
                indexed("c7", "Другой collectToolCalls объединяет аргументы вызова инструмента."),
                indexed("c8", "Совсем нерелевантный текст про погоду.")));
        FakeModel model = new FakeModel();
        model.answer = REWRITTEN;
        RagService rag = new RagService(embeddings, index, COLLECTION, 5);
        return new Fixture(rag, embeddings, index, store, model,
                RagSearchConfig.defaults());
    }

    private static final class Fixture {
        final RagService rag;
        final FakeEmbeddings embeddings;
        final FakeIndex index;
        final FakeStore store;
        final FakeModel model;
        final RagSearchConfig config;
        RagSearchPipeline pipeline;

        Fixture(RagService rag, FakeEmbeddings embeddings, FakeIndex index, FakeStore store,
                FakeModel model, RagSearchConfig config) {
            this.rag = rag;
            this.embeddings = embeddings;
            this.index = index;
            this.store = store;
            this.model = model;
            this.config = config;
            this.pipeline = newPipeline();
        }

        RagSearchPipeline newPipeline() {
            LexicalIndexProvider lexical = new LexicalIndexProvider(store);
            QueryRewriter rewriter = new QueryRewriter(model, Duration.ofSeconds(2), 60);
            return new RagSearchPipeline(rag, lexical, rewriter, config);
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
            return List.of(new float[]{0.1f, 0.2f, 0.3f});
        }
    }

    private static final class FakeIndex implements VectorIndexPort {

        final List<Integer> limits = new ArrayList<>();
        List<ScoredChunk> result = List.of();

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
            limits.add(topK);
            return result;
        }

        @Override
        public int pointsCount(String collection) {
            return 0;
        }

        @Override
        public boolean healthy() {
            return true;
        }
    }

    private static final class FakeStore implements DocumentIndexStore {

        final Map<String, List<IndexedChunk>> chunks = new LinkedHashMap<>();
        int reads;

        @Override
        public void replaceStrategy(String strategy, List<IndexedChunk> chunks,
                                    List<float[]> vectors, String model, int dim) {
            throw new UnsupportedOperationException("read-only store");
        }

        @Override
        public List<IndexedChunk> readChunks(String strategy) {
            reads++;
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

    private static final class FakeModel implements ModelPort {

        final List<ChatCommand> commands = new ArrayList<>();
        volatile String answer = "краткий запрос";
        volatile RuntimeException failure;

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            commands.add(command);
            if (failure != null) {
                throw failure;
            }
            return new ChatResult(answer, List.of(), "stop", null);
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            return chat(command);
        }
    }
}
