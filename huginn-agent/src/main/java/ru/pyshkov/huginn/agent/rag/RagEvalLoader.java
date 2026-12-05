package ru.pyshkov.huginn.agent.rag;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Загружает конфигурацию RAG-проверки из JSON.
 *
 * <p>Формат: {@code {"version":1,"topK":5,"questions":[...]}}. Требуется ровно
 * 10 вопросов, уникальные id и непустые question/source/chunkId/anchor/expected
 * и groups фактов. Неизвестные поля игнорируются. Ошибки чтения файла, битый JSON
 * и нарушения формата различаются по тексту; в сообщениях о вопросах есть номер
 * и id.</p>
 */
public final class RagEvalLoader {

    /** Обязательное число контрольных вопросов. */
    public static final int REQUIRED_QUESTIONS = 10;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Читает и проверяет конфигурацию.
     *
     * @param path путь к JSON-файлу
     * @return проверенная конфигурация
     * @throws IllegalArgumentException если путь не задан
     * @throws RagEvalException        если файл не найден, не читается, содержит
     *                                 битый JSON или неверный формат
     */
    public RagEvalConfig load(Path path) {
        if (path == null) {
            throw new IllegalArgumentException("Путь к конфигурации RAG-проверки обязателен");
        }
        if (!Files.exists(path)) {
            throw new RagEvalException("Файл конфигурации RAG-проверки не найден: " + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new RagEvalException("Путь к конфигурации RAG-проверки не является файлом: " + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RagEvalException("Не удалось прочитать файл конфигурации RAG-проверки "
                    + path + ": " + e.getMessage(), e);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new RagEvalException("Некорректный JSON в файле конфигурации RAG-проверки "
                    + path + ": " + e.getOriginalMessage(), e);
        }
        if (root == null || root.isNull()) {
            throw new RagEvalException("Файл конфигурации RAG-проверки пуст: " + path);
        }
        if (!root.isObject()) {
            throw new RagEvalException("Корень конфигурации RAG-проверки должен быть "
                    + "JSON-объектом: " + path);
        }
        int version = requiredInt(root, "version", "конфигурация");
        if (version <= 0) {
            throw new RagEvalException("version должен быть положительным: " + version);
        }
        int topK = requiredInt(root, "topK", "конфигурация");
        if (topK <= 0) {
            throw new RagEvalException("topK должен быть положительным: " + topK);
        }
        JsonNode questionsNode = root.get("questions");
        if (questionsNode == null || !questionsNode.isArray()) {
            throw new RagEvalException("В конфигурации RAG-проверки отсутствует массив questions");
        }
        List<RagEvalQuestion> questions = new ArrayList<>(questionsNode.size());
        Set<String> ids = new LinkedHashSet<>();
        for (int index = 0; index < questionsNode.size(); index++) {
            questions.add(parseQuestion(questionsNode.get(index), index, ids));
        }
        if (questions.size() != REQUIRED_QUESTIONS) {
            throw new RagEvalException("Конфигурация RAG-проверки должна содержать ровно "
                    + REQUIRED_QUESTIONS + " вопросов, найдено " + questions.size());
        }
        return new RagEvalConfig(version, topK, questions);
    }

    private static RagEvalQuestion parseQuestion(JsonNode node, int index, Set<String> ids) {
        String position = "вопрос #" + (index + 1);
        if (node == null || !node.isObject()) {
            throw new RagEvalException(position + ": должен быть JSON-объектом");
        }
        String id = requiredText(node, "id", position);
        String label = position + " (id " + id + ")";
        JsonNode chunkIdNode = node.get("chunkId");
        if (chunkIdNode == null || chunkIdNode.isNull() || !chunkIdNode.isTextual()
                || chunkIdNode.asText().isBlank()) {
            throw new RagEvalException(label + ": chunkId обязателен");
        }
        String chunkId = chunkIdNode.asText().strip();
        String question = requiredText(node, "question", label);
        String source = requiredText(node, "source", label);
        String anchor = requiredText(node, "anchor", label);
        String expected = requiredText(node, "expected", label);
        if (!ids.add(id)) {
            throw new RagEvalException(label + ": повторяющийся id вопроса");
        }
        JsonNode factsNode = node.get("facts");
        if (factsNode == null || !factsNode.isArray() || factsNode.isEmpty()) {
            throw new RagEvalException(label + ": список facts обязателен и не может быть пустым");
        }
        List<List<String>> facts = new ArrayList<>(factsNode.size());
        for (int groupIndex = 0; groupIndex < factsNode.size(); groupIndex++) {
            JsonNode groupNode = factsNode.get(groupIndex);
            if (groupNode == null || !groupNode.isArray() || groupNode.isEmpty()) {
                throw new RagEvalException(label + ": группа фактов #" + (groupIndex + 1)
                        + " должна быть непустым массивом");
            }
            List<String> group = new ArrayList<>(groupNode.size());
            for (int alternativeIndex = 0; alternativeIndex < groupNode.size(); alternativeIndex++) {
                JsonNode alternative = groupNode.get(alternativeIndex);
                if (alternative == null || !alternative.isTextual()
                        || alternative.asText().isBlank()) {
                    throw new RagEvalException(label + ": альтернатива #" + (alternativeIndex + 1)
                            + " в группе фактов #" + (groupIndex + 1)
                            + " должна быть непустой строкой");
                }
                group.add(alternative.asText().strip());
            }
            facts.add(List.copyOf(group));
        }
        return new RagEvalQuestion(id, question, source, chunkId, anchor, expected, facts);
    }

    private static String requiredText(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual() || value.asText().isBlank()) {
            throw new RagEvalException(label + ": поле " + field
                    + " обязательно и не может быть пустым");
        }
        return value.asText().strip();
    }

    private static int requiredInt(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isIntegralNumber()) {
            throw new RagEvalException(label + ": поле " + field + " должно быть целым числом");
        }
        return value.asInt();
    }
}
