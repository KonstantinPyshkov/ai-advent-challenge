package ru.pyshkov.huginn.agent.rag.control;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * Загружает {@code config/day28/rag-control.json}.
 *
 * <p>Ошибки не пробрасываются наружу: загрузчик возвращает
 * {@link RagControlConfig#disabled(String)} с понятной причиной, поэтому
 * приложение стартует и без файла, и с битым конфигом. Сетевых вызовов нет.</p>
 */
public final class RagControlConfigLoader {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Читает конфигурацию.
     *
     * @param path путь к JSON-файлу
     * @return проверенная конфигурация или выключенная заглушка с причиной
     */
    public RagControlConfig load(Path path) {
        try {
            return parse(path);
        } catch (Problem e) {
            return RagControlConfig.disabled(e.getMessage());
        } catch (RuntimeException e) {
            String message = e.getMessage();
            return RagControlConfig.disabled("Не удалось прочитать конфигурацию контрольного "
                    + "прогона: " + (message == null || message.isBlank()
                    ? e.getClass().getSimpleName() : message));
        }
    }

    private static RagControlConfig parse(Path path) {
        if (path == null) {
            throw new Problem("Путь к конфигурации контрольного прогона не задан");
        }
        if (!Files.exists(path)) {
            throw new Problem("Файл конфигурации контрольного прогона не найден: " + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new Problem("Путь к конфигурации контрольного прогона не является файлом: "
                    + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new Problem("Не удалось прочитать конфигурацию контрольного прогона "
                    + path + ": " + e.getMessage());
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new Problem("Некорректный JSON в конфигурации контрольного прогона "
                    + path + ": " + e.getOriginalMessage());
        }
        if (root == null || root.isNull() || root.isEmpty()) {
            throw new Problem("Конфигурация контрольного прогона пуста: " + path);
        }
        if (!root.isObject()) {
            throw new Problem("Корень конфигурации контрольного прогона должен быть "
                    + "JSON-объектом: " + path);
        }

        boolean enabled = requiredBoolean(root, "enabled");
        String questionsPath = filePath(root, "questionsPath");
        String trapsPath = filePath(root, "trapsPath");
        String resultsLocal = filePath(root, "resultsLocal");
        String resultsCloud = filePath(root, "resultsCloud");
        int topK = positiveInt(root, "topK");
        int reducedTopK = positiveInt(root, "reducedTopK");
        if (reducedTopK > topK) {
            throw new Problem("reducedTopK не может быть больше topK: " + reducedTopK
                    + " > " + topK);
        }
        int maxRetries = nonNegativeInt(root, "maxRetries");
        if (maxRetries > 10) {
            throw new Problem("maxRetries слишком велик: " + maxRetries);
        }
        int maxOutputTokens = positiveInt(root, "maxOutputTokens");
        String schemaVersion = requiredText(root, "schemaVersion");

        return new RagControlConfig(enabled, questionsPath, trapsPath, resultsLocal,
                resultsCloud, topK, reducedTopK, maxRetries, maxOutputTokens,
                schemaVersion, null);
    }

    private static String requiredText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || !node.isTextual() || node.asText().isBlank()) {
            throw new Problem("Поле " + field + " в конфигурации контрольного прогона "
                    + "обязательно и не может быть пустым");
        }
        return node.asText().strip();
    }

    private static boolean requiredBoolean(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || !node.isBoolean()) {
            throw new Problem("Поле " + field + " в конфигурации контрольного прогона "
                    + "должно быть true или false");
        }
        return node.asBoolean();
    }

    private static int positiveInt(JsonNode root, String field) {
        int value = integer(root, field);
        if (value <= 0) {
            throw new Problem("Поле " + field + " в конфигурации контрольного прогона "
                    + "должно быть положительным: " + value);
        }
        return value;
    }

    private static int nonNegativeInt(JsonNode root, String field) {
        int value = integer(root, field);
        if (value < 0) {
            throw new Problem("Поле " + field + " в конфигурации контрольного прогона "
                    + "не может быть отрицательным: " + value);
        }
        return value;
    }

    private static int integer(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || !node.isIntegralNumber()) {
            throw new Problem("Поле " + field + " в конфигурации контрольного прогона "
                    + "должно быть целым числом");
        }
        return node.asInt();
    }

    private static String filePath(JsonNode root, String field) {
        String value = requiredText(root, field);
        try {
            Path.of(value);
        } catch (InvalidPathException e) {
            throw new Problem("Поле " + field + " в конфигурации контрольного прогона "
                    + "содержит некорректный путь: " + value);
        }
        return value;
    }

    /** Внутренняя ошибка разбора: текст сразу пригоден для статуса. */
    private static final class Problem extends RuntimeException {
        private Problem(String message) {
            super(message);
        }
    }
}
