package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.IndexedChunk;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Загружает обе стратегии индекса Дня 21 из SQLite в векторное хранилище.
 *
 * <p>Коллекции: {@value #FIXED_COLLECTION} и {@value #STRUCTURAL_COLLECTION}.
 * Читаются только SQLite и векторный индекс: Ollama и эмбеддинги не вызываются.
 * Перед загрузкой проверяется совпадение числа чанков и векторов; после загрузки
 * число точек сверяется с числом чанков.</p>
 */
public final class QdrantIndexLoader {

    /** Коллекция fixed-стратегии. */
    public static final String FIXED_COLLECTION = "huginn_fixed";

    /** Коллекция structural-стратегии. */
    public static final String STRUCTURAL_COLLECTION = "huginn_structural";

    private static final List<StrategySpec> STRATEGIES = List.of(
            new StrategySpec("fixed", FIXED_COLLECTION),
            new StrategySpec("structural", STRUCTURAL_COLLECTION));

    /** Итоги загрузки одной стратегии. */
    public record StrategyLoad(String strategy, String collection, int chunks, int points) {
    }

    /** Полный отчёт загрузки. */
    public record Report(List<StrategyLoad> strategies) {

        /** Суммарное число загруженных точек. */
        public int totalPoints() {
            return strategies.stream().mapToInt(StrategyLoad::points).sum();
        }
    }

    private final PrintStream out;

    /** Создаёт загрузчик, печатающий прогресс в {@code System.out}. */
    public QdrantIndexLoader() {
        this(System.out);
    }

    /**
     * Создаёт загрузчик с заданным потоком прогресса.
     *
     * @param out поток для строк прогресса
     */
    public QdrantIndexLoader(PrintStream out) {
        if (out == null) {
            throw new IllegalArgumentException("Поток вывода обязателен");
        }
        this.out = out;
    }

    /**
     * Загружает стратегии {@code fixed} и {@code structural}.
     *
     * @param store    хранилище SQLite-индекса
     * @param index    векторный индекс
     * @param recreate пересоздать коллекции перед загрузкой
     * @return отчёт с числом чанков и точек по стратегиям
     */
    public Report loadAll(DocumentIndexStore store, VectorIndexPort index, boolean recreate) {
        if (store == null) {
            throw new IllegalArgumentException("Хранилище индекса обязательно");
        }
        if (index == null) {
            throw new IllegalArgumentException("Векторный индекс обязателен");
        }
        List<StrategyLoad> loads = new ArrayList<>(STRATEGIES.size());
        List<PreparedStrategy> prepared = new ArrayList<>(STRATEGIES.size());
        for (StrategySpec spec : STRATEGIES) {
            prepared.add(prepare(store, spec));
        }
        for (PreparedStrategy strategy : prepared) {
            loads.add(load(index, recreate, strategy));
        }
        Report report = new Report(List.copyOf(loads));
        out.printf(Locale.ROOT, "Qdrant: %d стратегий, %d точек%n",
                report.strategies().size(), report.totalPoints());
        return report;
    }

    private PreparedStrategy prepare(DocumentIndexStore store, StrategySpec spec) {
        if (!store.hasStrategy(spec.strategy())) {
            throw new VectorIndexException("Стратегия " + spec.strategy()
                    + " не найдена в БД индекса: сначала выполните индексацию");
        }
        List<IndexedChunk> chunks = store.readChunks(spec.strategy());
        List<float[]> vectors = store.readVectors(spec.strategy());
        if (chunks.size() != vectors.size()) {
            throw new VectorIndexException("Стратегия " + spec.strategy()
                    + ": чанков " + chunks.size() + ", векторов " + vectors.size()
                    + " — загрузка невозможна");
        }
        DocumentIndexStore.StrategyMeta meta = store.meta(spec.strategy());
        int dim = dimension(meta, vectors, spec.strategy());
        for (int position = 0; position < vectors.size(); position++) {
            float[] vector = vectors.get(position);
            if (vector == null || vector.length != dim) {
                throw new VectorIndexException("Стратегия " + spec.strategy()
                        + ", чанк " + chunks.get(position).chunkId()
                        + ": размерность вектора " + (vector == null ? 0 : vector.length)
                        + " вместо " + dim);
            }
        }
        List<VectorPoint> points = new ArrayList<>(chunks.size());
        for (int position = 0; position < chunks.size(); position++) {
            IndexedChunk chunk = chunks.get(position);
            points.add(new VectorPoint(chunk.chunkId(), vectors.get(position), payload(chunk)));
        }
        return new PreparedStrategy(spec, chunks.size(), dim, points);
    }

    private StrategyLoad load(VectorIndexPort index, boolean recreate, PreparedStrategy strategy) {
        StrategySpec spec = strategy.spec();
        if (recreate) {
            index.recreateCollection(spec.collection(), strategy.dimension());
        } else {
            index.ensureCollection(spec.collection(), strategy.dimension());
        }
        index.upsert(spec.collection(), strategy.points());
        int count = index.pointsCount(spec.collection());
        if (count != strategy.chunks()) {
            throw new VectorIndexException("Коллекция " + spec.collection()
                    + " содержит " + count + " точек вместо " + strategy.chunks()
                    + " после загрузки стратегии " + spec.strategy());
        }
        out.printf(Locale.ROOT, "Стратегия %s: %d чанков, %d точек -> %s%s%n",
                spec.strategy(), strategy.chunks(), count, spec.collection(),
                recreate ? " (пересоздана)" : "");
        return new StrategyLoad(spec.strategy(), spec.collection(), strategy.chunks(), count);
    }

    private static int dimension(DocumentIndexStore.StrategyMeta meta, List<float[]> vectors,
                                 String strategy) {
        if (meta != null && meta.dim() > 0) {
            return meta.dim();
        }
        if (!vectors.isEmpty() && vectors.get(0) != null && vectors.get(0).length > 0) {
            return vectors.get(0).length;
        }
        throw new VectorIndexException("Стратегия " + strategy
                + ": не удалось определить размерность вектора");
    }

    private static Map<String, Object> payload(IndexedChunk chunk) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("chunk_id", chunk.chunkId());
        payload.put("strategy", chunk.strategy());
        payload.put("source", chunk.source());
        payload.put("title", chunk.title());
        payload.put("section", chunk.section());
        payload.put("text", chunk.text());
        return payload;
    }

    private record StrategySpec(String strategy, String collection) {
    }

    private record PreparedStrategy(StrategySpec spec, int chunks, int dimension,
                                    List<VectorPoint> points) {
    }
}
