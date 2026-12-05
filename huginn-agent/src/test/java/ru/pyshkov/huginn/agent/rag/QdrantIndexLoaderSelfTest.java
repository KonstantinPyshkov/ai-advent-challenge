package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.IndexedChunk;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Самотест загрузчика индекса в векторное хранилище на фейковых хранилище
 * и векторном индексе: обе стратегии, пересоздание, сверка числа точек
 * и ошибки несовпадения данных.
 */
public final class QdrantIndexLoaderSelfTest {

    public static void main(String[] args) {
        loadsBothStrategies();
        recreatesCollections();
        chunkVectorMismatchIsReported();
        vectorDimensionMismatchIsReported();
        missingStrategyIsReported();
        pointCountMismatchIsReported();
        System.out.println("QdrantIndexLoaderSelfTest OK");
    }

    private static void loadsBothStrategies() {
        FakeStore store = new FakeStore();
        store.put("fixed", chunks("fixed", 3), vectors(3));
        store.put("structural", chunks("structural", 2), vectors(2));
        FakeIndex index = new FakeIndex();
        ByteArrayOutputStream logBytes = new ByteArrayOutputStream();
        QdrantIndexLoader loader = new QdrantIndexLoader(
                new PrintStream(logBytes, true, StandardCharsets.UTF_8));

        QdrantIndexLoader.Report report = loader.loadAll(store, index, false);
        require(report.strategies().size() == 2,
                "стратегий в отчёте: " + report.strategies().size());
        require(report.totalPoints() == 5, "точек в отчёте: " + report.totalPoints());
        require(index.ensured.equals(List.of(
                        QdrantIndexLoader.FIXED_COLLECTION,
                        QdrantIndexLoader.STRUCTURAL_COLLECTION)),
                "ensure: " + index.ensured);
        require(index.recreated.isEmpty(), "recreate без флага: " + index.recreated);
        require(index.upserted.get(QdrantIndexLoader.FIXED_COLLECTION).size() == 3,
                "fixed points: " + index.upserted.get(QdrantIndexLoader.FIXED_COLLECTION).size());
        require(index.upserted.get(QdrantIndexLoader.STRUCTURAL_COLLECTION).size() == 2,
                "structural points: "
                        + index.upserted.get(QdrantIndexLoader.STRUCTURAL_COLLECTION).size());
        require(index.dims.get(QdrantIndexLoader.FIXED_COLLECTION) == 4,
                "dim fixed: " + index.dims.get(QdrantIndexLoader.FIXED_COLLECTION));

        VectorPoint first = index.upserted.get(QdrantIndexLoader.FIXED_COLLECTION).get(0);
        require("fixed-a-00000".equals(first.id()), "id точки: " + first.id());
        require(first.vector().length == 4, "размерность вектора точки");
        require("fixed-a-00000".equals(first.payload().get("chunk_id")),
                "payload.chunk_id: " + first.payload());
        require("fixed".equals(first.payload().get("strategy")),
                "payload.strategy: " + first.payload());
        require("data/documents/a.md".equals(first.payload().get("source")),
                "payload.source: " + first.payload());
        require("a.md".equals(first.payload().get("title")),
                "payload.title: " + first.payload());
        require("Раздел 1".equals(first.payload().get("section")),
                "payload.section: " + first.payload());
        require("текст 0".equals(first.payload().get("text")),
                "payload.text: " + first.payload());

        String log = logBytes.toString(StandardCharsets.UTF_8);
        require(log.contains("Стратегия fixed") && log.contains("3 чанков")
                        && log.contains("3 точек") && log.contains("huginn_fixed"),
                "прогресс fixed: " + log);
        require(log.contains("Стратегия structural") && log.contains("2 чанков")
                        && log.contains("huginn_structural"),
                "прогресс structural: " + log);
    }

    private static void recreatesCollections() {
        FakeStore store = new FakeStore();
        store.put("fixed", chunks("fixed", 2), vectors(2));
        store.put("structural", chunks("structural", 1), vectors(1));
        FakeIndex index = new FakeIndex();
        QdrantIndexLoader loader = new QdrantIndexLoader(
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

        loader.loadAll(store, index, true);
        require(index.recreated.equals(List.of(
                        QdrantIndexLoader.FIXED_COLLECTION,
                        QdrantIndexLoader.STRUCTURAL_COLLECTION)),
                "recreate: " + index.recreated);
        require(index.ensured.isEmpty(), "ensure при recreate: " + index.ensured);
        require(index.upserted.get(QdrantIndexLoader.FIXED_COLLECTION).size() == 2,
                "fixed points после recreate");
    }

    private static void chunkVectorMismatchIsReported() {
        FakeStore store = new FakeStore();
        store.put("fixed", chunks("fixed", 3), vectors(3));
        store.put("structural", chunks("structural", 2), vectors(1));
        FakeIndex index = new FakeIndex();
        QdrantIndexLoader loader = new QdrantIndexLoader(
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            loader.loadAll(store, index, false);
            throw new AssertionError("ожидалась ошибка несовпадения чанков и векторов");
        } catch (VectorIndexException e) {
            require(e.getMessage().contains("structural"),
                    "сообщение без стратегии: " + e.getMessage());
            require(e.getMessage().contains("2") && e.getMessage().contains("1"),
                    "сообщение без чисел: " + e.getMessage());
        }
        require(index.ensured.isEmpty(), "индекс тронут при ошибке: " + index.ensured);
        require(index.upserted.isEmpty(), "upsert при ошибке: " + index.upserted);
    }

    private static void vectorDimensionMismatchIsReported() {
        FakeStore store = new FakeStore();
        store.put("fixed", chunks("fixed", 1), List.of(new float[]{1.0f, 2.0f, 3.0f}));
        store.put("structural", chunks("structural", 1), vectors(1));
        FakeIndex index = new FakeIndex();
        QdrantIndexLoader loader = new QdrantIndexLoader(
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            loader.loadAll(store, index, false);
            throw new AssertionError("ожидалась ошибка размерности вектора");
        } catch (VectorIndexException e) {
            require(e.getMessage().contains("fixed"), "сообщение: " + e.getMessage());
            require(e.getMessage().contains("3") && e.getMessage().contains("4"),
                    "сообщение без размерностей: " + e.getMessage());
        }
        require(index.ensured.isEmpty(), "индекс тронут при ошибке: " + index.ensured);
    }

    private static void missingStrategyIsReported() {
        FakeStore store = new FakeStore();
        store.put("structural", chunks("structural", 1), vectors(1));
        FakeIndex index = new FakeIndex();
        QdrantIndexLoader loader = new QdrantIndexLoader(
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            loader.loadAll(store, index, false);
            throw new AssertionError("ожидалась ошибка отсутствующей стратегии");
        } catch (VectorIndexException e) {
            require(e.getMessage().contains("fixed"), "сообщение: " + e.getMessage());
        }
        require(index.ensured.isEmpty(), "индекс тронут при ошибке: " + index.ensured);
    }

    private static void pointCountMismatchIsReported() {
        FakeStore store = new FakeStore();
        store.put("fixed", chunks("fixed", 3), vectors(3));
        store.put("structural", chunks("structural", 1), vectors(1));
        FakeIndex index = new FakeIndex();
        index.countOverride = 1;
        QdrantIndexLoader loader = new QdrantIndexLoader(
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            loader.loadAll(store, index, false);
            throw new AssertionError("ожидалась ошибка числа точек");
        } catch (VectorIndexException e) {
            require(e.getMessage().contains("точек"), "сообщение: " + e.getMessage());
            require(e.getMessage().contains("1") && e.getMessage().contains("3"),
                    "сообщение без чисел: " + e.getMessage());
        }
    }

    private static List<IndexedChunk> chunks(String strategy, int count) {
        List<IndexedChunk> chunks = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            String text = "текст " + index;
            chunks.add(new IndexedChunk(strategy, "data/documents/a.md", "a.md",
                    "Раздел " + (index + 1),
                    strategy + "-a-" + String.format(Locale.ROOT, "%05d", index),
                    index, text, text.length()));
        }
        return chunks;
    }

    private static List<float[]> vectors(int count) {
        List<float[]> vectors = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            vectors.add(new float[]{index, 1.0f, 2.0f, 3.0f});
        }
        return vectors;
    }

    private static final class FakeStore implements DocumentIndexStore {

        private final Map<String, List<IndexedChunk>> chunks = new LinkedHashMap<>();
        private final Map<String, List<float[]>> vectors = new LinkedHashMap<>();
        private final Map<String, StrategyMeta> metas = new LinkedHashMap<>();

        void put(String strategy, List<IndexedChunk> strategyChunks, List<float[]> strategyVectors) {
            chunks.put(strategy, List.copyOf(strategyChunks));
            vectors.put(strategy, List.copyOf(strategyVectors));
            metas.put(strategy, new StrategyMeta("fake-embed", 4, strategyChunks.size(),
                    strategyChunks.stream().mapToInt(IndexedChunk::chars).sum(),
                    "2026-12-05T00:00:00Z"));
        }

        @Override
        public void replaceStrategy(String strategy, List<IndexedChunk> strategyChunks,
                                    List<float[]> strategyVectors, String model, int dim) {
            throw new UnsupportedOperationException("загрузчик не должен писать в SQLite");
        }

        @Override
        public List<IndexedChunk> readChunks(String strategy) {
            return chunks.getOrDefault(strategy, List.of());
        }

        @Override
        public List<float[]> readVectors(String strategy) {
            return vectors.getOrDefault(strategy, List.of());
        }

        @Override
        public StrategyMeta meta(String strategy) {
            return metas.get(strategy);
        }

        @Override
        public boolean hasStrategy(String strategy) {
            return chunks.containsKey(strategy);
        }
    }

    private static final class FakeIndex implements VectorIndexPort {

        final List<String> ensured = new ArrayList<>();
        final List<String> recreated = new ArrayList<>();
        final Map<String, List<VectorPoint>> upserted = new LinkedHashMap<>();
        final Map<String, Integer> dims = new LinkedHashMap<>();
        final Map<String, Integer> counts = new LinkedHashMap<>();
        int countOverride = -1;

        @Override
        public void ensureCollection(String collection, int dim) {
            ensured.add(collection);
            dims.put(collection, dim);
            counts.putIfAbsent(collection, 0);
        }

        @Override
        public void recreateCollection(String collection, int dim) {
            recreated.add(collection);
            dims.put(collection, dim);
            counts.put(collection, 0);
        }

        @Override
        public void upsert(String collection, List<VectorPoint> points) {
            upserted.computeIfAbsent(collection, key -> new ArrayList<>()).addAll(points);
            counts.put(collection, points.size());
        }

        @Override
        public List<ScoredChunk> search(String collection, float[] vector, int topK) {
            return List.of();
        }

        @Override
        public int pointsCount(String collection) {
            return countOverride >= 0 ? countOverride : counts.getOrDefault(collection, 0);
        }

        @Override
        public boolean healthy() {
            return true;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
