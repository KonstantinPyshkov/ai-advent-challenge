package ru.pyshkov.huginn.agent.rag;

import java.util.List;

/** Порт векторного индекса: коллекции, точки и поиск ближайших соседей. */
public interface VectorIndexPort {

    /**
     * Создаёт коллекцию с косинусной метрикой, если её нет.
     *
     * @param collection имя коллекции
     * @param dim        размерность векторов
     * @throws VectorIndexException если коллекция уже существует с другой размерностью
     */
    void ensureCollection(String collection, int dim);

    /** Удаляет коллекцию, если она есть, и создаёт её заново с заданной размерностью. */
    void recreateCollection(String collection, int dim);

    /** Загружает точки в коллекцию; пустой список не делает запроса. */
    void upsert(String collection, List<VectorPoint> points);

    /**
     * Ищет ближайшие точки к вектору.
     *
     * @param collection имя коллекции
     * @param vector     вектор запроса
     * @param topK       положительное число результатов
     * @return найденные чанки в порядке убывания релевантности
     */
    List<ScoredChunk> search(String collection, float[] vector, int topK);

    /** Возвращает число точек в коллекции. */
    int pointsCount(String collection);

    /** Проверяет доступность векторного хранилища; сетевые ошибки не пробрасываются. */
    boolean healthy();
}
