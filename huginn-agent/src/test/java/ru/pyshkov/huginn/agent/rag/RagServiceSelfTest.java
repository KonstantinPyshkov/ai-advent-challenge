package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.EmbeddingPort;

import java.util.ArrayList;
import java.util.List;

/**
 * Самотест {@link RagService} на фейковых портах: один эмбеддинг, передача
 * вектора и topK в поиск, ошибки без тихого отката.
 */
public final class RagServiceSelfTest {

    public static void main(String[] args) {
        embedsQuestion();
        retrievesWithConfiguredTopK();
        truncatesToTopK();
        limitIsApplied();
        blankCollectionUsesDefault();
        emptyEmbeddingIsReported();
        emptyVectorIsReported();
        embeddingFailureIsWrapped();
        searchFailureIsWrapped();
        constructorAndArgumentsAreChecked();
        System.out.println("RagServiceSelfTest OK");
    }

    private static void embedsQuestion() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        FakeIndex index = new FakeIndex();
        RagService service = new RagService(embeddings, index, "huginn_structural", 5);

        float[] vector = service.embed("Когда основана Москва?");
        require(vector.length == 3, "размерность вектора: " + vector.length);
        require(embeddings.requests.size() == 1, "вызовов эмбеддинга: "
                + embeddings.requests.size());
        require(embeddings.requests.get(0).equals(List.of("Когда основана Москва?")),
                "текст эмбеддинга: " + embeddings.requests.get(0));
    }

    private static void retrievesWithConfiguredTopK() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        FakeIndex index = new FakeIndex();
        index.result = List.of(
                new ScoredChunk("c1", "structural", "a.md", "a.md", "Раздел", "текст", 0.9),
                new ScoredChunk("c2", "structural", "a.md", "a.md", "Раздел", "текст", 0.5));
        RagService service = new RagService(embeddings, index, "huginn_structural", 2);

        List<ScoredChunk> found = service.retrieve("вопрос", "huginn_fixed");
        require(found.size() == 2, "найдено чанков: " + found.size());
        require(index.collections.equals(List.of("huginn_fixed")),
                "коллекция поиска: " + index.collections);
        require(index.topKs.equals(List.of(2)), "topK поиска: " + index.topKs);
        require(index.vectors.size() == 1, "поиск без вектора");
        require(index.vectors.get(0).length == 3, "вектор в поиск не передан");
        require(embeddings.requests.size() == 1, "эмбеддинг вызван не один раз");
    }

    private static void truncatesToTopK() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        FakeIndex index = new FakeIndex();
        index.result = List.of(
                new ScoredChunk("c1", "structural", "a.md", "a.md", "Раздел", "текст", 0.9),
                new ScoredChunk("c2", "structural", "a.md", "a.md", "Раздел", "текст", 0.8),
                new ScoredChunk("c3", "structural", "a.md", "a.md", "Раздел", "текст", 0.7));
        RagService service = new RagService(embeddings, index, "huginn_structural", 1);

        List<ScoredChunk> found = service.retrieve("вопрос", "huginn_structural");
        require(found.size() == 1, "topK не ограничил выдачу: " + found.size());
        require("c1".equals(found.get(0).chunkId()), "порядок выдачи нарушен");
    }

    private static void limitIsApplied() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        FakeIndex index = new FakeIndex();
        List<ScoredChunk> many = new ArrayList<>();
        for (int number = 1; number <= 25; number++) {
            many.add(new ScoredChunk("c" + number, "structural", "a.md", "a.md",
                    "Раздел", "текст", 1.0 - number * 0.01));
        }
        index.result = List.copyOf(many);
        RagService service = new RagService(embeddings, index, "huginn_structural", 2);

        List<ScoredChunk> found = service.search(new float[]{0.1f}, "huginn_fixed", 20);
        require(found.size() == 20, "limit не применился: " + found.size());
        require(index.topKs.equals(List.of(20)), "limit не передан в индекс: " + index.topKs);

        List<ScoredChunk> retrieved = service.retrieve("вопрос", "huginn_fixed", 3);
        require(retrieved.size() == 3, "retrieve limit: " + retrieved.size());
        require(embeddings.requests.size() == 1, "эмбеддинг вызван не один раз");

        expectIllegal(() -> service.search(new float[]{0.1f}, "huginn_fixed", 0));
        expectIllegal(() -> service.search(new float[]{0.1f}, "huginn_fixed", 101));
        expectIllegal(() -> service.retrieve("вопрос", "huginn_fixed", 101));
    }

    private static void blankCollectionUsesDefault() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        FakeIndex index = new FakeIndex();
        RagService service = new RagService(embeddings, index, "huginn_structural", 5);

        service.search(new float[]{0.1f}, null);
        service.search(new float[]{0.1f}, "  ");
        require(index.collections.equals(List.of("huginn_structural", "huginn_structural")),
                "коллекция по умолчанию: " + index.collections);
    }

    private static void emptyEmbeddingIsReported() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        embeddings.result = List.of();
        FakeIndex index = new FakeIndex();
        RagService service = new RagService(embeddings, index, "huginn_structural", 5);

        RagException error = expectRag(() -> service.embed("вопрос"));
        require(error.getMessage().contains("пуст"), "сообщение: " + error.getMessage());
        require(index.collections.isEmpty(), "поиск выполнен после пустого эмбеддинга");
    }

    private static void emptyVectorIsReported() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        embeddings.result = List.of(new float[0]);
        RagService service = new RagService(embeddings, new FakeIndex(),
                "huginn_structural", 5);

        RagException error = expectRag(() -> service.embed("вопрос"));
        require(error.getMessage().contains("пуст"), "сообщение: " + error.getMessage());
    }

    private static void embeddingFailureIsWrapped() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        embeddings.failure = new IllegalStateException("Ollama недоступна");
        RagService service = new RagService(embeddings, new FakeIndex(),
                "huginn_structural", 5);

        RagException error = expectRag(() -> service.embed("вопрос"));
        require(error.getMessage().contains("Ollama недоступна"),
                "сообщение: " + error.getMessage());
        require(error.getCause() == embeddings.failure, "причина не сохранена");
    }

    private static void searchFailureIsWrapped() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        FakeIndex index = new FakeIndex();
        index.failure = new IllegalStateException("Qdrant недоступен");
        RagService service = new RagService(embeddings, index, "huginn_structural", 5);

        RagException error = expectRag(() -> service.retrieve("вопрос", "huginn_fixed"));
        require(error.getMessage().contains("huginn_fixed"),
                "сообщение без коллекции: " + error.getMessage());
        require(error.getMessage().contains("Qdrant недоступен"),
                "сообщение: " + error.getMessage());
        require(error.getCause() == index.failure, "причина не сохранена");
    }

    private static void constructorAndArgumentsAreChecked() {
        FakeEmbeddings embeddings = new FakeEmbeddings();
        FakeIndex index = new FakeIndex();
        expectIllegal(() -> new RagService(null, index, "c", 1));
        expectIllegal(() -> new RagService(embeddings, null, "c", 1));
        expectIllegal(() -> new RagService(embeddings, index, " ", 1));
        expectIllegal(() -> new RagService(embeddings, index, "c", 0));
        RagService service = new RagService(embeddings, index, "c", 1);
        expectIllegal(() -> service.embed(" "));
        expectIllegal(() -> service.search(null, "c"));
    }

    private static RagException expectRag(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидалась RagException");
        } catch (RagException e) {
            return e;
        }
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

    private static final class FakeEmbeddings implements EmbeddingPort {

        final List<List<String>> requests = new ArrayList<>();
        List<float[]> result = List.of(new float[]{0.1f, 0.2f, 0.3f});
        RuntimeException failure;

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
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }

    private static final class FakeIndex implements VectorIndexPort {

        final List<String> collections = new ArrayList<>();
        final List<float[]> vectors = new ArrayList<>();
        final List<Integer> topKs = new ArrayList<>();
        List<ScoredChunk> result = List.of();
        RuntimeException failure;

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
            collections.add(collection);
            vectors.add(vector);
            topKs.add(topK);
            if (failure != null) {
                throw failure;
            }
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
}
