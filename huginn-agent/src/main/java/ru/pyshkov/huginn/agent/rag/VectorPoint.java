package ru.pyshkov.huginn.agent.rag;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Точка векторного индекса.
 *
 * @param id      идентификатор чанка, из которого строится UUID точки
 * @param vector  вектор размерности коллекции
 * @param payload метаданные чанка; значения не могут быть {@code null}
 */
public record VectorPoint(String id, float[] vector, Map<String, Object> payload) {

    public VectorPoint {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Идентификатор точки обязателен");
        }
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("Вектор точки обязателен и не может быть пустым");
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        if (payload != null) {
            for (Map.Entry<String, Object> entry : payload.entrySet()) {
                String key = entry.getKey();
                if (key == null || key.isBlank()) {
                    throw new IllegalArgumentException("Ключ payload не может быть пустым");
                }
                if (entry.getValue() == null) {
                    throw new IllegalArgumentException("Значение payload " + key + " не может быть null");
                }
                copy.put(key, entry.getValue());
            }
        }
        payload = Map.copyOf(copy);
    }
}
