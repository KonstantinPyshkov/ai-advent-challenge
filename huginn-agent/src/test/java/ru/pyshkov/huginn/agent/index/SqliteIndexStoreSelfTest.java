package ru.pyshkov.huginn.agent.index;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Самотест SQLite-хранилища индекса: обе стратегии, векторы, метаданные и изоляция замены. */
public final class SqliteIndexStoreSelfTest {

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("day21-index-store");
        try {
            run(dir.resolve("index.db").toString());
        } finally {
            deleteRecursively(dir);
        }
        System.out.println("SqliteIndexStoreSelfTest OK");
    }

    private static void run(String db) {
        SqliteDocumentIndexStore store = new SqliteDocumentIndexStore(db);
        require(!store.hasStrategy("fixed"), "новая БД уже содержит fixed");
        require(store.meta("fixed") == null, "метаданные новой стратегии не null");
        require(store.readChunks("fixed").isEmpty(), "новая стратегия с чанками");

        List<IndexedChunk> fixed = chunks("fixed", "a", 3);
        List<float[]> fixedVectors = vectors(3, 4, 0);
        store.replaceStrategy("fixed", fixed, fixedVectors, "test-model", 4);
        require(store.hasStrategy("fixed"), "fixed не сохранён");
        assertChunks(store.readChunks("fixed"), fixed);
        assertVectors(store.readVectors("fixed"), fixedVectors);
        DocumentIndexStore.StrategyMeta fixedMeta = store.meta("fixed");
        require(fixedMeta != null, "нет метаданных fixed");
        require("test-model".equals(fixedMeta.model()), "model: " + fixedMeta.model());
        require(fixedMeta.dim() == 4, "dim: " + fixedMeta.dim());
        require(fixedMeta.chunks() == 3, "chunks: " + fixedMeta.chunks());
        require(fixedMeta.chars() == totalChars(fixed), "chars: " + fixedMeta.chars());
        Instant.parse(fixedMeta.createdAt());

        List<IndexedChunk> structural = chunks("structural", "a", 2);
        List<float[]> structuralVectors = vectors(2, 4, 10);
        store.replaceStrategy("structural", structural, structuralVectors, "test-model", 4);
        require(store.hasStrategy("structural"), "structural не сохранён");
        assertChunks(store.readChunks("structural"), structural);

        List<IndexedChunk> replacedFixed = chunks("fixed", "b", 2);
        List<float[]> replacedVectors = vectors(2, 4, 20);
        store.replaceStrategy("fixed", replacedFixed, replacedVectors, "other-model", 4);
        assertChunks(store.readChunks("fixed"), replacedFixed);
        assertVectors(store.readVectors("fixed"), replacedVectors);
        DocumentIndexStore.StrategyMeta replacedMeta = store.meta("fixed");
        require("other-model".equals(replacedMeta.model()), "fixed model не заменён");
        require(replacedMeta.chunks() == 2, "fixed chunks не заменены");
        assertChunks(store.readChunks("structural"), structural);
        assertVectors(store.readVectors("structural"), structuralVectors);
        require("test-model".equals(store.meta("structural").model()),
                "structural пострадал при замене fixed");

        Set<String> ids = new HashSet<>();
        for (IndexedChunk chunk : store.readChunks("fixed")) {
            ids.add(chunk.chunkId());
        }
        for (IndexedChunk chunk : store.readChunks("structural")) {
            ids.add(chunk.chunkId());
        }
        require(ids.size() == 4, "chunk_id не уникальны: " + ids.size());

        List<IndexedChunk> duplicates = new ArrayList<>(replacedFixed);
        duplicates.set(1, copyWithId(replacedFixed.get(1), replacedFixed.get(0).chunkId()));
        try {
            store.replaceStrategy("fixed", duplicates, vectors(2, 4, 30), "other-model", 4);
            throw new AssertionError("ожидалась ошибка уникальности chunk_id");
        } catch (IllegalStateException e) {
            require(e.getMessage() != null && e.getMessage().contains("fixed"),
                    "сообщение об ошибке: " + e.getMessage());
        }
        assertChunks(store.readChunks("fixed"), replacedFixed);
    }

    private static void assertChunks(List<IndexedChunk> actual, List<IndexedChunk> expected) {
        require(actual.size() == expected.size(), "чанков " + actual.size()
                + " вместо " + expected.size());
        for (int index = 0; index < expected.size(); index++) {
            require(actual.get(index).equals(expected.get(index)),
                    "чанк " + index + " не совпал: " + actual.get(index));
        }
    }

    private static void assertVectors(List<float[]> actual, List<float[]> expected) {
        require(actual.size() == expected.size(), "векторов " + actual.size()
                + " вместо " + expected.size());
        for (int index = 0; index < expected.size(); index++) {
            float[] left = actual.get(index);
            float[] right = expected.get(index);
            require(left.length == right.length, "размерность вектора " + index);
            for (int position = 0; position < left.length; position++) {
                require(Float.compare(left[position], right[position]) == 0,
                        "значение вектора " + index + "/" + position);
            }
        }
    }

    private static List<IndexedChunk> chunks(String strategy, String sourceBase, int count) {
        List<IndexedChunk> chunks = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            String text = "текст " + strategy + " " + sourceBase + " " + index
                    + " " + "x".repeat(20 + index);
            chunks.add(new IndexedChunk(strategy, "data/documents/" + sourceBase + ".md",
                    sourceBase + ".md", "## Раздел", strategy + "-" + sourceBase + "-"
                    + String.format("%05d", index), index, text, text.length()));
        }
        return chunks;
    }

    private static IndexedChunk copyWithId(IndexedChunk chunk, String chunkId) {
        return new IndexedChunk(chunk.strategy(), chunk.source(), chunk.title(), chunk.section(),
                chunkId, chunk.ordinal(), chunk.text(), chunk.chars());
    }

    private static List<float[]> vectors(int count, int dim, int shift) {
        List<float[]> vectors = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            float[] vector = new float[dim];
            for (int position = 0; position < dim; position++) {
                vector[position] = shift + index + position * 0.25f;
            }
            vectors.add(vector);
        }
        return vectors;
    }

    private static int totalChars(List<IndexedChunk> chunks) {
        return chunks.stream().mapToInt(IndexedChunk::chars).sum();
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
