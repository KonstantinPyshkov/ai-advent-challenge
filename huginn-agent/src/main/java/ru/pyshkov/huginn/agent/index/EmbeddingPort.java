package ru.pyshkov.huginn.agent.index;

import java.util.List;

/** Порт получения эмбеддингов для чанков. */
public interface EmbeddingPort {

    /** Имя модели эмбеддингов. */
    String model();

    /** Размерность вектора, известная после первого успешного запроса; 0 — пока неизвестна. */
    int dimension();

    /**
     * Возвращает по вектору на каждый текст в порядке входа.
     *
     * @param texts тексты чанков
     * @return векторы той же длины, что и {@code texts}
     */
    List<float[]> embed(List<String> texts);
}
