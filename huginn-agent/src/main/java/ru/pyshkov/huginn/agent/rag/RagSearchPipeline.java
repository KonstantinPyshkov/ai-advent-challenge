package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.IndexedChunk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Двухэтапный RAG-поиск: векторная выдача, порог, лексический BM25 и слияние RRF.
 *
 * <p>Эмбеддинг выполняет только {@link #prepare(String, boolean)}; {@link #search}
 * эмбеддинг не делает и пригоден для повторных запусков по одной и той же
 * подготовке на разных нарезках и режимах. Векторная ветка ищет по
 * переформулированному запросу, лексическая — по исходному вопросу: так BM25
 * сохраняет точные слова пользователя ({@code tool_calls}, {@code tool_name},
 * {@code 0.1.11}), даже если переформулировка их переставила или потеряла.
 * Лексическая ветка добавляет только редкие точные технические токены, чтобы
 * на обычных книжных вопросах не засорять контекст частыми словами; её хиты
 * получают небольшой бонус RRF, чтобы точное совпадение не вытеснялось
 * переформулированным векторным списком.</p>
 */
public final class RagSearchPipeline {

    /** Кандидат вошёл в контекст. */
    public static final String STATUS_CONTEXT = "context";
    /** Векторный кандидат отброшен порогом. */
    public static final String STATUS_BELOW_THRESHOLD = "below-threshold";
    /** Кандидат прошёл порог, но не вошёл в top-K. */
    public static final String STATUS_NOT_SELECTED = "not-selected";

    private static final int MAX_CANDIDATES = 40;

    /**
     * Бонус к RRF-оценке точного технического лексического совпадения.
     *
     * <p>Лексическая ветка уже отфильтрована редким техническим гейтом, поэтому
     * её хит — это точное имя или версия из вопроса. Небольшой бонус поднимает
     * такой чанк выше обычных векторных кандидатов, когда переформулированный
     * векторный список конкурирует за те же места в top-K.</p>
     */
    private static final double EXACT_MATCH_BONUS = 0.005;

    private final RagService rag;
    private final LexicalIndexProvider lexical;
    private final QueryRewriter rewriter;
    private final RagSearchConfig config;

    public RagSearchPipeline(RagService rag, LexicalIndexProvider lexical,
                             QueryRewriter rewriter, RagSearchConfig config) {
        if (rag == null) {
            throw new IllegalArgumentException("RagService обязателен");
        }
        if (lexical == null) {
            throw new IllegalArgumentException("Лексический индекс обязателен");
        }
        if (rewriter == null) {
            throw new IllegalArgumentException("Переформулировщик запроса обязателен");
        }
        if (config == null) {
            throw new IllegalArgumentException("Параметры поиска обязательны");
        }
        this.rag = rag;
        this.lexical = lexical;
        this.rewriter = rewriter;
        this.config = config;
    }

    /**
     * Готовит запрос: при необходимости переформулирует и ровно один раз
     * получает эмбеддинг.
     *
     * <p>После успешной переформулировки в запрос возвращаются точные токены
     * исходного вопроса (латинские идентификаторы и версии), чтобы BM25 не
     * терял имена вроде {@code tool_calls} или {@code 0.1.11}. При откате
     * переформулировки (ошибка, таймаут, пустой ответ) ничего не добавляется:
     * поиск идёт по исходному вопросу.</p>
     *
     * @param question исходный вопрос
     * @param rewrite  нужно ли переформулировать вопрос моделью
     * @return подготовленный запрос
     */
    public PreparedQuery prepare(String question, boolean rewrite) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("Вопрос обязателен");
        }
        String query = question;
        boolean changed = false;
        String error = null;
        if (rewrite) {
            QueryRewriter.Rewritten rewritten = rewriter.rewrite(question);
            if (rewritten.query() != null && !rewritten.query().isBlank()) {
                query = rewritten.query();
            }
            changed = rewritten.changed();
            error = rewritten.error();
            if (error == null) {
                String preserved = QueryRewriter.preserveExactTokens(question, query);
                if (!preserved.equals(query)) {
                    query = preserved;
                    changed = true;
                }
            }
        }
        float[] vector = rag.embed(query);
        return new PreparedQuery(question, query, vector, changed, error);
    }

    /**
     * Готовит уже полный вопрос без переформулировки: эмбеддинг считается ровно
     * один раз, вектор и лексика идут по одной и той же строке, модель не
     * вызывается.
     *
     * <p>Используется в режиме диалога, где вопрос восстановлен из истории
     * заранее и не должен меняться переформулировщиком Дня 23.</p>
     *
     * @param question полный (восстановленный) вопрос
     * @return подготовленный запрос с {@code original == query == question}
     */
    public PreparedQuery prepareExact(String question) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("Вопрос обязателен");
        }
        float[] vector = rag.embed(question);
        return new PreparedQuery(question, question, vector, false, null);
    }

    /**
     * Выполняет поиск по подготовленному запросу.
     *
     * <p>Векторный поиск идёт по {@code prepared.query()}, лексический — по
     * {@code prepared.original()}; для V3 эти строки совпадают.</p>
     *
     * @param prepared   результат {@link #prepare(String, boolean)}
     * @param mode       режим поиска
     * @param strategy   имя стратегии нарезки для лексического индекса
     * @param collection коллекция Qdrant
     * @return контекст, полный список кандидатов и статистика
     */
    public SearchResult search(PreparedQuery prepared, SearchMode mode,
                               String strategy, String collection) {
        if (prepared == null) {
            throw new IllegalArgumentException("Подготовленный запрос обязателен");
        }
        if (mode == null) {
            throw new IllegalArgumentException("Режим поиска обязателен");
        }
        if (mode.lexical() && (strategy == null || strategy.isBlank())) {
            throw new IllegalArgumentException("Для лексического поиска нужна стратегия нарезки");
        }

        List<ScoredChunk> vectorHits = uniqueVector(
                rag.search(prepared.vector(), collection, config.retrieveTopK()));
        List<ScoredChunk> passed = new ArrayList<>();
        Set<String> dropped = new HashSet<>();
        for (ScoredChunk chunk : vectorHits) {
            if (mode.threshold() && chunk.score() < config.scoreThreshold()) {
                dropped.add(chunk.chunkId());
            } else {
                passed.add(chunk);
            }
        }

        List<Bm25Index.Hit> lexicalHits = List.of();
        if (mode.lexical()) {
            // Лексика ищет точные слова пользователя: переформулировка управляет
            // только вектором, иначе BM25 теряет tool_calls/tool_name из вопроса.
            // Фильтр оставляет только редкие технические токены, чтобы книжные
            // вопросы не засорялись частыми русскими словами.
            lexicalHits = uniqueLexical(lexical.forStrategy(strategy)
                    .search(prepared.original(), config.retrieveTopK(), true));
        }

        Map<String, ScoredChunk> vectorById = new LinkedHashMap<>();
        Map<String, Integer> vectorRanks = new HashMap<>();
        for (int index = 0; index < vectorHits.size(); index++) {
            ScoredChunk chunk = vectorHits.get(index);
            vectorById.put(chunk.chunkId(), chunk);
            vectorRanks.put(chunk.chunkId(), index + 1);
        }
        Map<String, Bm25Index.Hit> lexicalById = new LinkedHashMap<>();
        Map<String, Integer> lexicalRanks = new HashMap<>();
        for (int index = 0; index < lexicalHits.size(); index++) {
            Bm25Index.Hit hit = lexicalHits.get(index);
            lexicalById.put(hit.chunk().chunkId(), hit);
            lexicalRanks.put(hit.chunk().chunkId(), index + 1);
        }

        Map<String, Double> fusedScores = fuse(mode, passed, lexicalHits);
        List<String> contextIds = selectContext(mode, passed, fusedScores);
        Map<String, Integer> contextRanks = new HashMap<>();
        for (int index = 0; index < contextIds.size(); index++) {
            contextRanks.put(contextIds.get(index), index + 1);
        }
        List<ScoredChunk> context = buildContext(contextIds, vectorById, lexicalById);

        List<SearchCandidate> candidates = buildCandidates(vectorHits, lexicalHits,
                vectorRanks, lexicalRanks, lexicalById, dropped, fusedScores, contextRanks);

        int fused = mode.lexical() ? fusedScores.size() : passed.size();
        SearchStats stats = new SearchStats(mode, strategy, config.retrieveTopK(),
                config.topK(), config.scoreThreshold(), vectorHits.size(), passed.size(),
                vectorHits.size() - passed.size(), lexicalHits.size(), fused,
                context.size(), prepared.rewriteChanged(), prepared.rewriteError());
        String rewrittenQuery = prepared.rewriteChanged() ? prepared.query() : null;
        return new SearchResult(context, candidates, stats, rewrittenQuery, mode, strategy);
    }

    private static List<ScoredChunk> uniqueVector(List<ScoredChunk> found) {
        List<ScoredChunk> unique = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (found != null) {
            for (ScoredChunk chunk : found) {
                if (chunk != null && seen.add(chunk.chunkId())) {
                    unique.add(chunk);
                }
            }
        }
        return unique;
    }

    private static List<Bm25Index.Hit> uniqueLexical(List<Bm25Index.Hit> found) {
        List<Bm25Index.Hit> unique = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (found != null) {
            for (Bm25Index.Hit hit : found) {
                if (hit != null && seen.add(hit.chunk().chunkId())) {
                    unique.add(hit);
                }
            }
        }
        return unique;
    }

    /**
     * RRF: вес / (rrfK + rank), rank с единицы; без лексики слияния нет.
     * К каждому лексическому хиту добавляется {@link #EXACT_MATCH_BONUS}.
     */
    private Map<String, Double> fuse(SearchMode mode, List<ScoredChunk> passed,
                                     List<Bm25Index.Hit> lexicalHits) {
        Map<String, Double> fused = new LinkedHashMap<>();
        if (!mode.lexical()) {
            return fused;
        }
        for (int index = 0; index < passed.size(); index++) {
            fused.merge(passed.get(index).chunkId(),
                    config.vectorWeight() / (config.rrfK() + index + 1.0), Double::sum);
        }
        for (int index = 0; index < lexicalHits.size(); index++) {
            fused.merge(lexicalHits.get(index).chunk().chunkId(),
                    config.lexicalWeight() / (config.rrfK() + index + 1.0)
                            + EXACT_MATCH_BONUS, Double::sum);
        }
        return fused;
    }

    private List<String> selectContext(SearchMode mode, List<ScoredChunk> passed,
                                       Map<String, Double> fusedScores) {
        List<String> ids = new ArrayList<>();
        if (mode.lexical()) {
            fusedScores.entrySet().stream()
                    .sorted((left, right) -> {
                        int byScore = Double.compare(right.getValue(), left.getValue());
                        return byScore != 0 ? byScore : left.getKey().compareTo(right.getKey());
                    })
                    .limit(config.topK())
                    .forEach(entry -> ids.add(entry.getKey()));
        } else {
            for (ScoredChunk chunk : passed) {
                if (ids.size() >= config.topK()) {
                    break;
                }
                ids.add(chunk.chunkId());
            }
        }
        return ids;
    }

    private static List<ScoredChunk> buildContext(List<String> contextIds,
                                                  Map<String, ScoredChunk> vectorById,
                                                  Map<String, Bm25Index.Hit> lexicalById) {
        List<ScoredChunk> context = new ArrayList<>();
        for (String chunkId : contextIds) {
            ScoredChunk vector = vectorById.get(chunkId);
            if (vector != null) {
                context.add(vector);
                continue;
            }
            Bm25Index.Hit hit = lexicalById.get(chunkId);
            if (hit != null) {
                IndexedChunk chunk = hit.chunk();
                context.add(new ScoredChunk(chunk.chunkId(), chunk.strategy(), chunk.source(),
                        chunk.title(), chunk.section(), chunk.text(), hit.score()));
            }
        }
        return List.copyOf(context);
    }

    private static List<SearchCandidate> buildCandidates(
            List<ScoredChunk> vectorHits,
            List<Bm25Index.Hit> lexicalHits,
            Map<String, Integer> vectorRanks,
            Map<String, Integer> lexicalRanks,
            Map<String, Bm25Index.Hit> lexicalById,
            Set<String> dropped,
            Map<String, Double> fusedScores,
            Map<String, Integer> contextRanks) {
        List<Draft> drafts = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ScoredChunk chunk : vectorHits) {
            if (!seen.add(chunk.chunkId())) {
                continue;
            }
            Bm25Index.Hit lexical = lexicalById.get(chunk.chunkId());
            boolean inContext = contextRanks.containsKey(chunk.chunkId());
            boolean belowThreshold = dropped.contains(chunk.chunkId());
            String status = inContext ? STATUS_CONTEXT
                    : belowThreshold ? STATUS_BELOW_THRESHOLD : STATUS_NOT_SELECTED;
            double fused = fusedScores.getOrDefault(chunk.chunkId(), 0.0);
            drafts.add(new Draft(chunk.chunkId(), chunk.title(), chunk.section(), chunk.source(),
                    chunk.text(), chunk.score(),
                    lexical == null ? 0.0 : lexical.score(), fused,
                    vectorRanks.getOrDefault(chunk.chunkId(), 0),
                    lexical == null ? 0 : lexicalRanks.getOrDefault(chunk.chunkId(), 0),
                    lexical == null ? "vector" : "both", status,
                    contextRanks.getOrDefault(chunk.chunkId(), 0), chunk.score()));
        }
        for (Bm25Index.Hit hit : lexicalHits) {
            IndexedChunk chunk = hit.chunk();
            if (!seen.add(chunk.chunkId())) {
                continue;
            }
            boolean inContext = contextRanks.containsKey(chunk.chunkId());
            String status = inContext ? STATUS_CONTEXT : STATUS_NOT_SELECTED;
            double fused = fusedScores.getOrDefault(chunk.chunkId(), 0.0);
            drafts.add(new Draft(chunk.chunkId(), chunk.title(), chunk.section(), chunk.source(),
                    chunk.text(), 0.0, hit.score(), fused, 0,
                    lexicalRanks.getOrDefault(chunk.chunkId(), 0), "lexical", status,
                    contextRanks.getOrDefault(chunk.chunkId(), 0), fused));
        }

        Comparator<Draft> byScore = Comparator
                .comparingDouble(Draft::sortScore).reversed()
                .thenComparing(Draft::chunkId);
        List<Draft> ordered = new ArrayList<>();
        drafts.stream()
                .filter(draft -> draft.status().equals(STATUS_CONTEXT))
                .sorted(Comparator.comparingInt(Draft::contextRank))
                .forEach(ordered::add);
        drafts.stream()
                .filter(draft -> !draft.status().equals(STATUS_CONTEXT))
                .filter(draft -> !draft.origin().equals("lexical"))
                .sorted(byScore)
                .forEach(ordered::add);
        drafts.stream()
                .filter(draft -> !draft.status().equals(STATUS_CONTEXT))
                .filter(draft -> draft.origin().equals("lexical"))
                .sorted(byScore)
                .forEach(ordered::add);

        List<SearchCandidate> candidates = new ArrayList<>();
        for (int index = 0; index < ordered.size() && index < MAX_CANDIDATES; index++) {
            Draft draft = ordered.get(index);
            candidates.add(new SearchCandidate(draft.chunkId(), draft.title(), draft.section(),
                    draft.source(), draft.text(), draft.vectorScore(), draft.lexicalScore(),
                    draft.fusedScore(), draft.vectorRank(), draft.lexicalRank(), draft.origin(),
                    draft.status(), index + 1));
        }
        return List.copyOf(candidates);
    }

    /**
     * Подготовленный запрос.
     *
     * @param original       исходный вопрос — по нему ищет лексика
     * @param query          запрос для эмбеддинга (переформулированный с точными токенами)
     * @param vector         эмбеддинг {@code query}
     * @param rewriteChanged меняла ли переформулировка запрос
     * @param rewriteError   причина отката к исходному вопросу или {@code null}
     */
    public record PreparedQuery(String original, String query, float[] vector,
                                boolean rewriteChanged, String rewriteError) {
    }

    /** Результат поиска. */
    public record SearchResult(List<ScoredChunk> context, List<SearchCandidate> candidates,
                               SearchStats stats, String rewrittenQuery, SearchMode mode,
                               String strategy) {
    }

    /**
     * Статистика поиска.
     *
     * @param mode             режим
     * @param strategy         стратегия нарезки
     * @param retrieveTopK     кандидатов до фильтрации
     * @param topK             чанков в контексте
     * @param threshold        порог
     * @param vectorFound      векторных кандидатов получено
     * @param vectorPassed     прошло порог
     * @param vectorDropped    отброшено порогом
     * @param lexicalFound     лексических кандидатов получено
     * @param fused            объединено RRF (для режимов без лексики — прошло порог)
     * @param context          чанков в контексте
     * @param rewriteChanged   изменила ли переформулировка запрос
     * @param rewriteError     причина отката к исходному вопросу или {@code null}
     */
    public record SearchStats(SearchMode mode, String strategy, int retrieveTopK, int topK,
                              double threshold, int vectorFound, int vectorPassed,
                              int vectorDropped, int lexicalFound, int fused, int context,
                              boolean rewriteChanged, String rewriteError) {
    }

    /**
     * Кандидат поиска для трассировки и калибровки порога.
     *
     * @param chunkId     идентификатор чанка
     * @param title       заголовок
     * @param section     секция
     * @param source      исходный документ
     * @param text        текст чанка
     * @param vectorScore косинусная близость (0 — если векторной оценки нет)
     * @param lexicalScore оценка BM25 (0 — если лексической оценки нет)
     * @param fusedScore  оценка RRF (0 — если слияния не было)
     * @param vectorRank  ранг в векторной выдаче (0 — если нет)
     * @param lexicalRank ранг в лексической выдаче (0 — если нет)
     * @param origin      {@code vector}, {@code lexical} или {@code both}
     * @param status      {@code context}, {@code below-threshold} или {@code not-selected}
     * @param rank        позиция в списке кандидатов с единицы
     */
    public record SearchCandidate(String chunkId, String title, String section, String source,
                                  String text, double vectorScore, double lexicalScore,
                                  double fusedScore, int vectorRank, int lexicalRank,
                                  String origin, String status, int rank) {
    }

    private record Draft(String chunkId, String title, String section, String source, String text,
                         double vectorScore, double lexicalScore, double fusedScore,
                         int vectorRank, int lexicalRank, String origin, String status,
                         int contextRank, double sortScore) {
    }
}
