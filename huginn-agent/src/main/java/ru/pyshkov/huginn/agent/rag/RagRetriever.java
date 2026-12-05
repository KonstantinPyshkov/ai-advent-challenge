package ru.pyshkov.huginn.agent.rag;

import java.util.List;

/** Порт RAG-поиска: эмбеддинг вопроса и поиск ближайших чанков. */
public interface RagRetriever {

    /** Возвращает вектор вопроса. */
    float[] embed(String question);

    /** Ищет topK чанков в указанной коллекции. */
    List<ScoredChunk> search(float[] vector, String collection);

    /** Возвращает вектор вопроса и topK чанков указанной коллекции. */
    List<ScoredChunk> retrieve(String question, String collection);
}
