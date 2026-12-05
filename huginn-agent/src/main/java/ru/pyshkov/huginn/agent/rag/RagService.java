package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.EmbeddingPort;

import java.util.ArrayList;
import java.util.List;

/**
 * RAG-поиск через {@link EmbeddingPort} и {@link VectorIndexPort}.
 *
 * <p>Эмбеддинг вопроса всегда один: {@code retrieve} вызывает
 * {@link #embed(String)} ровно один раз и передаёт полученный вектор в поиск.
 * Любая ошибка эмбеддинга или поиска оборачивается в {@link RagException}
 * с понятным текстом; тихого отката к ответу без RAG нет.</p>
 */
public final class RagService implements RagRetriever {

    private final EmbeddingPort embeddings;
    private final VectorIndexPort index;
    private final String collection;
    private final int topK;

    /**
     * Создаёт сервис.
     *
     * @param embeddings порт эмбеддингов
     * @param index      векторный индекс
     * @param collection коллекция по умолчанию для пустого имени в запросе
     * @param topK       число результатов поиска
     */
    public RagService(EmbeddingPort embeddings, VectorIndexPort index,
                      String collection, int topK) {
        if (embeddings == null) {
            throw new IllegalArgumentException("Порт эмбеддингов обязателен");
        }
        if (index == null) {
            throw new IllegalArgumentException("Векторный индекс обязателен");
        }
        if (collection == null || collection.isBlank()) {
            throw new IllegalArgumentException("Имя коллекции обязательно");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("topK должен быть положительным: " + topK);
        }
        this.embeddings = embeddings;
        this.index = index;
        this.collection = collection;
        this.topK = topK;
    }

    /** Коллекция по умолчанию. */
    public String collection() {
        return collection;
    }

    /** Настроенный topK. */
    public int topK() {
        return topK;
    }

    @Override
    public float[] embed(String question) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("Вопрос обязателен");
        }
        List<float[]> vectors;
        try {
            vectors = embeddings.embed(List.of(question));
        } catch (RuntimeException e) {
            throw new RagException("Не удалось получить эмбеддинг вопроса: " + message(e), e);
        }
        if (vectors == null || vectors.isEmpty()) {
            throw new RagException("Модель эмбеддингов вернула пустой результат для вопроса");
        }
        float[] vector = vectors.get(0);
        if (vector == null || vector.length == 0) {
            throw new RagException("Модель эмбеддингов вернула пустой вектор для вопроса");
        }
        return vector;
    }

    @Override
    public List<ScoredChunk> search(float[] vector, String collection) {
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("Вектор запроса обязателен и не может быть пустым");
        }
        String target = collection == null || collection.isBlank() ? this.collection : collection;
        List<ScoredChunk> found;
        try {
            found = index.search(target, vector, topK);
        } catch (RuntimeException e) {
            throw new RagException("Не удалось выполнить поиск в коллекции " + target
                    + ": " + message(e), e);
        }
        if (found == null) {
            return List.of();
        }
        List<ScoredChunk> copy = new ArrayList<>(found.size());
        for (ScoredChunk chunk : found) {
            if (chunk != null) {
                copy.add(chunk);
            }
        }
        if (copy.size() > topK) {
            copy = copy.subList(0, topK);
        }
        return List.copyOf(copy);
    }

    /** Ищет topK чанков в коллекции по умолчанию. */
    public List<ScoredChunk> search(float[] vector) {
        return search(vector, collection);
    }

    @Override
    public List<ScoredChunk> retrieve(String question, String collection) {
        float[] vector = embed(question);
        return search(vector, collection);
    }

    /** Ищет topK чанков в коллекции по умолчанию. */
    public List<ScoredChunk> retrieve(String question) {
        return retrieve(question, collection);
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }
}
