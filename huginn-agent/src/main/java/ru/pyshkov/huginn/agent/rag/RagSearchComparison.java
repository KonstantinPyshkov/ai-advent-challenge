package ru.pyshkov.huginn.agent.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.IndexedChunk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Сравнение четырёх режимов RAG-поиска на двух стратегиях нарезки.
 *
 * <p>Для каждого вопроса эмбеддинг вычисляется дважды: без переформулировки и
 * с ней ({@link RagSearchPipeline#prepare(String, boolean)}). Оба подготовленных
 * запроса переиспользуются для стратегий {@code structural} и {@code fixed} и
 * всех режимов. Нужный чанк находится по фразе-якорю; для основного вопроса
 * стратегия {@code structural} обязана дать {@link RagEvalQuestion#chunkId()}.
 * На каждую стратегию выполняется 4 поиска, итого 8 на вопрос.</p>
 *
 * <p>Модель вызывается только для переформулировки внутри {@code prepare};
 * ответы не генерируются. Отчёт сохраняется в JSON, полные тексты чанков в
 * него не попадают.</p>
 */
public final class RagSearchComparison {

    /** Стратегия структурной нарезки. */
    public static final String STRATEGY_STRUCTURAL = "structural";
    /** Стратегия фиксированной нарезки. */
    public static final String STRATEGY_FIXED = "fixed";
    /** Фаза прогресса: вопрос обработан. */
    public static final String PHASE_QUESTION = "question";

    private static final List<String> STRATEGIES =
            List.of(STRATEGY_STRUCTURAL, STRATEGY_FIXED);
    private static final int MAX_VECTOR_CANDIDATES = 20;
    private static final String ORIGIN_VECTOR = "vector";
    private static final String ORIGIN_BOTH = "both";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final RagSearchPipeline pipeline;
    private final DocumentIndexStore store;
    private final RagSearchConfig config;
    private final String structuralCollection;
    private final String fixedCollection;
    private final Path resultsPath;

    /**
     * Создаёт сравнение.
     *
     * @param pipeline            двухэтапный RAG-поиск
     * @param store               локальный индекс с двумя стратегиями
     * @param config              параметры поиска
     * @param structuralCollection коллекция Qdrant структурной нарезки
     * @param fixedCollection     коллекция Qdrant фиксированной нарезки
     * @param resultsPath         путь к JSON-отчёту
     */
    public RagSearchComparison(RagSearchPipeline pipeline, DocumentIndexStore store,
                               RagSearchConfig config, String structuralCollection,
                               String fixedCollection, Path resultsPath) {
        if (pipeline == null) {
            throw new IllegalArgumentException("RAG-поиск обязателен");
        }
        if (store == null) {
            throw new IllegalArgumentException("Хранилище индекса обязательно");
        }
        if (config == null) {
            throw new IllegalArgumentException("Параметры поиска обязательны");
        }
        if (structuralCollection == null || structuralCollection.isBlank()) {
            throw new IllegalArgumentException("Коллекция структурной нарезки обязательна");
        }
        if (fixedCollection == null || fixedCollection.isBlank()) {
            throw new IllegalArgumentException("Коллекция fixed обязательна");
        }
        if (resultsPath == null || resultsPath.toString().isBlank()) {
            throw new IllegalArgumentException("Путь к результатам обязателен");
        }
        this.pipeline = pipeline;
        this.store = store;
        this.config = config;
        this.structuralCollection = structuralCollection;
        this.fixedCollection = fixedCollection;
        this.resultsPath = resultsPath;
    }

    /**
     * Выполняет сравнение и сохраняет отчёт.
     *
     * @param main     основные вопросы с известным {@code chunkId}
     * @param exact    точные вопросы без {@code chunkId}
     * @param progress необязательный приёмник прогресса
     * @return отчёт, который также сохранён в {@code resultsPath}
     * @throws RagEvalException если якорь не найден/неоднозначен, данные вопроса
     *                          расходятся с индексом или отчёт не сохранился
     */
    public Report run(List<RagEvalQuestion> main, List<RagExactQuestion> exact,
                      Consumer<Progress> progress) {
        if (main == null) {
            throw new IllegalArgumentException("Список основных вопросов обязателен");
        }
        if (exact == null) {
            throw new IllegalArgumentException("Список точных вопросов обязателен");
        }
        List<RagEvalQuestion> mainQuestions = List.copyOf(main);
        List<RagExactQuestion> exactQuestions = List.copyOf(exact);
        int total = mainQuestions.size() + exactQuestions.size();
        List<QuestionResult> mainResults = new ArrayList<>(mainQuestions.size());
        List<QuestionResult> exactResults = new ArrayList<>(exactQuestions.size());
        int processed = 0;

        for (RagEvalQuestion question : mainQuestions) {
            Item item = new Item(question.id(), question.question(), question.anchor(),
                    question.chunkId());
            mainResults.add(compare(item));
            processed++;
            if (progress != null) {
                progress.accept(new Progress(processed, total, PHASE_QUESTION, question.id()));
            }
        }
        for (RagExactQuestion question : exactQuestions) {
            Item item = new Item(question.id(), question.question(), question.anchor(), null);
            exactResults.add(compare(item));
            processed++;
            if (progress != null) {
                progress.accept(new Progress(processed, total, PHASE_QUESTION, question.id()));
            }
        }

        Map<String, Map<String, ModeSummary>> summary = summarize(mainResults);
        Report report = new Report(generatedAt(), config.scoreThreshold(),
                config.retrieveTopK(), config.topK(), config.rrfK(), config.vectorWeight(),
                config.lexicalWeight(), modeIds(), indexes(), List.copyOf(mainResults),
                summary, winner(summary),
                new ExactBlock(List.copyOf(exactResults), summarize(exactResults)));
        save(report);
        return report;
    }

    /**
     * Сравнивает один вопрос по двум стратегиям и четырём режимам.
     */
    private QuestionResult compare(Item item) {
        RagSearchPipeline.PreparedQuery original = pipeline.prepare(item.question(), false);
        RagSearchPipeline.PreparedQuery rewritten = pipeline.prepare(item.question(), true);

        Map<String, String> expected = new LinkedHashMap<>();
        Map<String, List<VectorCandidate>> vectorOriginal = new LinkedHashMap<>();
        Map<String, List<VectorCandidate>> vectorRewritten = new LinkedHashMap<>();
        Map<String, Map<String, ModeResult>> results = new LinkedHashMap<>();

        for (String strategy : STRATEGIES) {
            IndexedChunk anchor = findAnchor(item, strategy, readChunks(strategy));
            if (STRATEGY_STRUCTURAL.equals(strategy)
                    && item.expectedStructuralChunkId() != null
                    && !anchor.chunkId().equals(item.expectedStructuralChunkId())) {
                throw new RagEvalException("вопрос " + item.id()
                        + ": данные не согласованы — в стратегии " + strategy
                        + " якорь найден в чанке " + anchor.chunkId()
                        + ", а в вопросе указан " + item.expectedStructuralChunkId());
            }
            expected.put(strategy, anchor.chunkId());
            String collection = collection(strategy);

            RagSearchPipeline.SearchResult vector = pipeline.search(
                    original, SearchMode.VECTOR, strategy, collection);
            RagSearchPipeline.SearchResult threshold = pipeline.search(
                    original, SearchMode.VECTOR_THRESHOLD, strategy, collection);
            RagSearchPipeline.SearchResult lexical = pipeline.search(
                    original, SearchMode.VECTOR_LEXICAL, strategy, collection);
            RagSearchPipeline.SearchResult full = pipeline.search(
                    rewritten, SearchMode.FULL, strategy, collection);

            Map<String, ModeResult> modes = new LinkedHashMap<>();
            modes.put(SearchMode.VECTOR.id(), cell(vector, anchor.chunkId()));
            modes.put(SearchMode.VECTOR_THRESHOLD.id(), cell(threshold, anchor.chunkId()));
            modes.put(SearchMode.VECTOR_LEXICAL.id(), cell(lexical, anchor.chunkId()));
            modes.put(SearchMode.FULL.id(), cell(full, anchor.chunkId()));
            results.put(strategy, modes);

            vectorOriginal.put(strategy, vectorCandidates(vector));
            vectorRewritten.put(strategy, vectorCandidates(full));
        }

        return new QuestionResult(item.id(), item.question(), rewritten.query(),
                rewritten.rewriteChanged(), expected, vectorOriginal, vectorRewritten, results);
    }

    private static IndexedChunk findAnchor(Item item, String strategy, List<IndexedChunk> chunks) {
        List<IndexedChunk> matches = new ArrayList<>();
        for (IndexedChunk chunk : chunks) {
            if (chunk != null && RagText.contains(chunk.text(), item.anchor())) {
                matches.add(chunk);
            }
        }
        if (matches.size() != 1) {
            throw new RagEvalException("вопрос " + item.id() + ": в стратегии " + strategy
                    + " фраза-якорь \"" + item.anchor() + "\" найдена " + matches.size()
                    + " раз(а), нужен ровно один чанк");
        }
        return matches.get(0);
    }

    private List<IndexedChunk> readChunks(String strategy) {
        try {
            List<IndexedChunk> chunks = store.readChunks(strategy);
            return chunks == null ? List.of() : chunks;
        } catch (RuntimeException e) {
            throw new RagEvalException("Не удалось прочитать чанки стратегии " + strategy
                    + ": " + message(e), e);
        }
    }

    private String collection(String strategy) {
        return STRATEGY_STRUCTURAL.equals(strategy) ? structuralCollection : fixedCollection;
    }

    private static ModeResult cell(RagSearchPipeline.SearchResult result, String expectedChunkId) {
        List<String> contextIds = new ArrayList<>(result.context().size());
        List<Double> scores = new ArrayList<>(result.context().size());
        int expectedRank = 0;
        for (ScoredChunk chunk : result.context()) {
            contextIds.add(chunk.chunkId());
            scores.add(chunk.score());
            if (expectedRank == 0 && chunk.chunkId().equals(expectedChunkId)) {
                expectedRank = contextIds.size();
            }
        }
        boolean hit = expectedRank > 0;
        int junk = contextIds.size() - (hit ? 1 : 0);
        RagSearchPipeline.SearchStats stats = result.stats();
        return new ModeResult(hit, junk, expectedRank, List.copyOf(contextIds),
                List.copyOf(scores), stats.vectorFound(), stats.vectorPassed(),
                stats.lexicalFound(), stats.fused());
    }

    private static List<VectorCandidate> vectorCandidates(
            RagSearchPipeline.SearchResult result) {
        return result.candidates().stream()
                .filter(candidate -> ORIGIN_VECTOR.equals(candidate.origin())
                        || ORIGIN_BOTH.equals(candidate.origin()))
                .filter(candidate -> candidate.vectorRank() > 0)
                .sorted(Comparator.comparingInt(RagSearchPipeline.SearchCandidate::vectorRank))
                .limit(MAX_VECTOR_CANDIDATES)
                .map(candidate -> new VectorCandidate(candidate.chunkId(),
                        candidate.vectorScore()))
                .toList();
    }

    private static Map<String, Map<String, ModeSummary>> summarize(
            List<QuestionResult> questions) {
        Map<String, Map<String, ModeSummary>> summary = new LinkedHashMap<>();
        for (String strategy : STRATEGIES) {
            Map<String, ModeSummary> byMode = new LinkedHashMap<>();
            for (SearchMode mode : SearchMode.values()) {
                int hits = 0;
                double junk = 0;
                double context = 0;
                double vectorFound = 0;
                double vectorPassed = 0;
                double lexicalFound = 0;
                double fused = 0;
                for (QuestionResult question : questions) {
                    ModeResult result = question.results().get(strategy).get(mode.id());
                    if (result == null) {
                        continue;
                    }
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
                byMode.put(mode.id(), new ModeSummary(hits, average(junk, count),
                        average(context, count), average(vectorFound, count),
                        average(vectorPassed, count), average(lexicalFound, count),
                        average(fused, count)));
            }
            summary.put(strategy, byMode);
        }
        return summary;
    }

    /** Среднее с округлением до 0,1; для пустого набора — 0. */
    private static double average(double total, int count) {
        if (count <= 0) {
            return 0.0;
        }
        return Math.round(total / count * 10.0) / 10.0;
    }

    /**
     * Победитель: больше попаданий по 4 режимам, затем меньше среднего мусора,
     * при полном равенстве — {@code structural}.
     */
    private static String winner(Map<String, Map<String, ModeSummary>> summary) {
        int structuralHits = hits(summary.get(STRATEGY_STRUCTURAL));
        int fixedHits = hits(summary.get(STRATEGY_FIXED));
        if (structuralHits != fixedHits) {
            return structuralHits > fixedHits ? STRATEGY_STRUCTURAL : STRATEGY_FIXED;
        }
        double structuralJunk = junk(summary.get(STRATEGY_STRUCTURAL));
        double fixedJunk = junk(summary.get(STRATEGY_FIXED));
        if (Double.compare(structuralJunk, fixedJunk) != 0) {
            return structuralJunk < fixedJunk ? STRATEGY_STRUCTURAL : STRATEGY_FIXED;
        }
        return STRATEGY_STRUCTURAL;
    }

    private static int hits(Map<String, ModeSummary> byMode) {
        int total = 0;
        for (ModeSummary summary : byMode.values()) {
            total += summary.hits();
        }
        return total;
    }

    private static double junk(Map<String, ModeSummary> byMode) {
        double total = 0;
        for (ModeSummary summary : byMode.values()) {
            total += summary.avgJunk();
        }
        return total;
    }

    private static List<String> modeIds() {
        List<String> modes = new ArrayList<>(SearchMode.values().length);
        for (SearchMode mode : SearchMode.values()) {
            modes.add(mode.id());
        }
        return List.copyOf(modes);
    }

    private List<IndexInfo> indexes() {
        List<IndexInfo> indexes = new ArrayList<>(STRATEGIES.size());
        for (String strategy : STRATEGIES) {
            indexes.add(new IndexInfo(strategy, readChunks(strategy).size()));
        }
        return List.copyOf(indexes);
    }

    private static String generatedAt() {
        return OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private void save(Report report) {
        Path parent = resultsPath.toAbsolutePath().getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(resultsPath.toFile(), report);
        } catch (IOException e) {
            throw new RagEvalException("Не удалось сохранить сравнение поиска в "
                    + resultsPath + ": " + e.getMessage(), e);
        }
    }

    /** Неизменяемая копия с сохранением порядка вставки (порядок важен в JSON). */
    private static <K, V> Map<K, V> ordered(Map<K, V> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    /** Вопрос сравнения: у основного есть ожидаемый chunkId, у точного — нет. */
    private record Item(String id, String question, String anchor,
                        String expectedStructuralChunkId) {
    }

    /**
     * Кандидат векторной выдачи для калибровки порога.
     *
     * @param chunkId идентификатор чанка
     * @param score   косинусная близость
     */
    public record VectorCandidate(String chunkId, double score) {
    }

    /**
     * Ячейка сравнения: результат одного режима на одной стратегии.
     *
     * @param hit         ожидаемый чанк попал в контекст
     * @param junk        чанков в контексте, не считая ожидаемого
     * @param expectedRank позиция ожидаемого чанка с единицы или 0
     * @param contextIds  идентификаторы контекста по порядку
     * @param scores      близость чанков контекста по порядку
     * @param vectorFound векторных кандидатов получено
     * @param vectorPassed прошло порог
     * @param lexicalFound лексических кандидатов получено
     * @param fused       объединено RRF (для режимов без лексики — прошло порог)
     */
    public record ModeResult(boolean hit, int junk, int expectedRank, List<String> contextIds,
                             List<Double> scores, int vectorFound, int vectorPassed,
                             int lexicalFound, int fused) {

        public ModeResult {
            contextIds = contextIds == null ? List.of() : List.copyOf(contextIds);
            scores = scores == null ? List.of() : List.copyOf(scores);
        }
    }

    /**
     * Строка отчёта по одному вопросу.
     *
     * @param id               идентификатор вопроса
     * @param question         текст вопроса
     * @param rewritten        запрос после переформулировки или исходный вопрос
     * @param rewrittenChanged изменила ли переформулировка запрос
     * @param expected         id чанка с якорем по каждой стратегии
     * @param vectorOriginal   векторные кандидаты исходного запроса
     * @param vectorRewritten  векторные кандидаты переформулированного запроса
     * @param results          ячейки по стратегиям и режимам
     */
    public record QuestionResult(String id,
                                 String question,
                                 String rewritten,
                                 boolean rewrittenChanged,
                                 Map<String, String> expected,
                                 Map<String, List<VectorCandidate>> vectorOriginal,
                                 Map<String, List<VectorCandidate>> vectorRewritten,
                                 Map<String, Map<String, ModeResult>> results) {

        public QuestionResult {
            expected = ordered(expected);
            vectorOriginal = copyCandidates(vectorOriginal);
            vectorRewritten = copyCandidates(vectorRewritten);
            results = ordered(results);
        }

        private static Map<String, List<VectorCandidate>> copyCandidates(
                Map<String, List<VectorCandidate>> source) {
            if (source == null) {
                return Map.of();
            }
            Map<String, List<VectorCandidate>> copy = new LinkedHashMap<>();
            source.forEach((strategy, candidates) ->
                    copy.put(strategy, candidates == null ? List.of() : List.copyOf(candidates)));
            return ordered(copy);
        }
    }

    /**
     * Сводка по одной стратегии и режиму.
     *
     * @param hits            число вопросов с попаданием
     * @param avgJunk         средний мусор в контексте
     * @param avgContext      средний размер контекста
     * @param avgVectorFound  среднее число векторных кандидатов
     * @param avgVectorPassed среднее число прошедших порог
     * @param avgLexicalFound среднее число лексических кандидатов
     * @param avgFused        среднее число объединённых RRF
     */
    public record ModeSummary(int hits,
                              double avgJunk,
                              double avgContext,
                              double avgVectorFound,
                              double avgVectorPassed,
                              double avgLexicalFound,
                              double avgFused) {
    }

    /**
     * Сведения об индексе стратегии.
     *
     * @param strategy имя стратегии
     * @param chunks   число чанков
     */
    public record IndexInfo(String strategy, int chunks) {
    }

    /**
     * Блок точных вопросов.
     *
     * @param questions строки отчёта
     * @param summary   сводка по стратегиям и режимам
     */
    public record ExactBlock(List<QuestionResult> questions,
                             Map<String, Map<String, ModeSummary>> summary) {

        public ExactBlock {
            questions = questions == null ? List.of() : List.copyOf(questions);
            summary = ordered(summary);
        }
    }

    /**
     * Полный отчёт сравнения.
     *
     * @param generatedAt    момент создания в ISO-8601
     * @param threshold      порог косинусной близости
     * @param retrieveTopK   кандидатов до фильтрации
     * @param topK           чанков в контексте
     * @param rrfK           константа сглаживания RRF
     * @param vectorWeight   вес векторного списка в RRF
     * @param lexicalWeight  вес лексического списка в RRF
     * @param modes          режимы в порядке сравнения
     * @param indexes        сведения об индексах стратегий
     * @param questions      строки по основным вопросам
     * @param summary        сводка по основным вопросам
     * @param winner         победившая стратегия
     * @param exact          отдельный блок точных вопросов
     */
    public record Report(String generatedAt,
                         double threshold,
                         int retrieveTopK,
                         int topK,
                         int rrfK,
                         double vectorWeight,
                         double lexicalWeight,
                         List<String> modes,
                         List<IndexInfo> indexes,
                         List<QuestionResult> questions,
                         Map<String, Map<String, ModeSummary>> summary,
                         String winner,
                         ExactBlock exact) {

        public Report {
            modes = modes == null ? List.of() : List.copyOf(modes);
            indexes = indexes == null ? List.of() : List.copyOf(indexes);
            questions = questions == null ? List.of() : List.copyOf(questions);
            summary = ordered(summary);
        }
    }

    /**
     * Событие прогресса.
     *
     * @param index      номер обработанного вопроса, начиная с 1
     * @param total      всего вопросов
     * @param phase      фаза обработки
     * @param questionId идентификатор вопроса
     */
    public record Progress(int index, int total, String phase, String questionId) {
    }
}
