package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.IndexedChunk;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Самотест {@link LexicalIndexProvider}: ленивый кэш, отдельные индексы, ошибка стратегии. */
public final class LexicalIndexProviderSelfTest {

    public static void main(String[] args) {
        buildsLazilyAndCaches();
        keepsStrategiesSeparate();
        unknownStrategyIsReported();
        System.out.println("LexicalIndexProviderSelfTest OK");
    }

    private static void buildsLazilyAndCaches() {
        FakeStore store = new FakeStore();
        store.chunks.put("structural", List.of(
                chunk("structural", "c1", "Москва"),
                chunk("structural", "c2", "Крепость")));
        LexicalIndexProvider provider = new LexicalIndexProvider(store);
        require(store.reads == 0, "index прочитан до первого запроса");

        Bm25Index first = provider.forStrategy("structural");
        Bm25Index second = provider.forStrategy("structural");
        require(first == second, "индекс не кэширован");
        require(store.reads == 1, "чтений индекса: " + store.reads);
        require(first.size() == 2, "размер индекса: " + first.size());
    }

    private static void keepsStrategiesSeparate() {
        FakeStore store = new FakeStore();
        store.chunks.put("structural", List.of(chunk("structural", "s1", "Москва")));
        store.chunks.put("fixed", List.of(chunk("fixed", "f1", "Москва"),
                chunk("fixed", "f2", "Крепость")));
        LexicalIndexProvider provider = new LexicalIndexProvider(store);
        require(provider.forStrategy("structural").size() == 1, "structural смешана");
        require(provider.forStrategy("fixed").size() == 2, "fixed смешана");
        require(provider.forStrategy("structural").size() == 1, "structural изменилась");
    }

    private static void unknownStrategyIsReported() {
        LexicalIndexProvider provider = new LexicalIndexProvider(new FakeStore());
        expectIllegal(() -> provider.forStrategy("missing"), "missing");
        expectIllegal(() -> provider.forStrategy(" "), "стратег");
        expectIllegal(() -> provider.forStrategy(null), "стратег");
    }

    private static void expectIllegal(Runnable action, String expectedText) {
        try {
            action.run();
            throw new AssertionError("ожидалась IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            require(e.getMessage() != null && e.getMessage().contains(expectedText),
                    "сообщение: " + e.getMessage());
        }
    }

    private static IndexedChunk chunk(String strategy, String id, String text) {
        return new IndexedChunk(strategy, "doc.md", "doc.md", "Раздел", id, 0,
                text, text.length());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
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
}
