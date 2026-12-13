package ru.pyshkov.huginn.agent.rag.control;

import ru.pyshkov.huginn.agent.rag.ScoredChunk;

import java.util.List;

/** Порт контрольного поиска: эмбеддинг вопроса и topK чанков коллекции. */
public interface RagControlRetriever {

    /** Возвращает вектор вопроса. */
    float[] embed(String question);

    /** Ищет до {@code limit} чанков в указанной коллекции. */
    List<ScoredChunk> search(float[] vector, String collection, int limit);
}
