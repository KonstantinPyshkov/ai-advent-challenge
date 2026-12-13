package ru.pyshkov.huginn.agent.rag.bench;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Загружает контрольные вопросы Дня 29 из {@code rag-eval.json}.
 *
 * <p>В отличие от {@link ru.pyshkov.huginn.agent.rag.control.RagControlQuestionLoader}
 * загрузчик не требует ровно 10 вопросов и 5 ловушек и не разрешает якорь по
 * индексу: вопросы Дня 29 — копия вопросов Дня 28, а индекс проверяется
 * отдельно. Файл принимает любое непустое число вопросов, но id должны быть
 * уникальны, а группы фактов — непустыми.</p>
 */
public final class Day29QuestionLoader {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Читает все вопросы файла.
     *
     * @param path путь к JSON
     * @return вопросы в порядке файла
     */
    public List<Day29Question> load(Path path) {
        JsonNode root = readObject(path);
        JsonNode array = root.get("questions");
        if (array == null || !array.isArray()) {
            throw new Day29BenchException("В файле вопросов Дня 29 отсутствует массив "
                    + "questions: " + path);
        }
        if (array.isEmpty()) {
            throw new Day29BenchException("Файл вопросов Дня 29 пуст: " + path);
        }
        Set<String> ids = new LinkedHashSet<>();
        List<Day29Question> questions = new ArrayList<>(array.size());
        for (int index = 0; index < array.size(); index++) {
            questions.add(parseQuestion(array.get(index), index, ids));
        }
        return List.copyOf(questions);
    }

    /**
     * Читает все вопросы и возвращает подмножество в заданном порядке.
     *
     * @param path путь к JSON
     * @param ids  идентификаторы в нужном порядке
     * @return выбранные вопросы
     */
    public List<Day29Question> load(Path path, List<String> ids) {
        List<Day29Question> all = load(path);
        if (ids == null) {
            return all;
        }
        Map<String, Day29Question> byId = new LinkedHashMap<>();
        for (Day29Question question : all) {
            byId.put(question.id(), question);
        }
        List<Day29Question> selected = new ArrayList<>(ids.size());
        for (String id : ids) {
            String value = id == null ? "" : id.strip();
            Day29Question question = byId.get(value);
            if (question == null) {
                throw new Day29BenchException("Вопрос не найден в файле Дня 29: " + id);
            }
            selected.add(question);
        }
        return List.copyOf(selected);
    }

    private static Day29Question parseQuestion(JsonNode node, int index, Set<String> ids) {
        String position = "вопрос #" + (index + 1);
        if (node == null || !node.isObject()) {
            throw new Day29BenchException(position + " должен быть JSON-объектом");
        }
        String id = requiredText(node, "id", position);
        String label = position + " (id " + id + ")";
        if (!ids.add(id)) {
            throw new Day29BenchException(label + ": повторяющийся id");
        }
        String question = requiredText(node, "question", label);
        String source = requiredText(node, "source", label);
        String anchor = optionalText(node, "anchor");
        String chunkId = optionalText(node, "chunkId");
        List<List<String>> facts = facts(node, label);
        return new Day29Question(id, question, facts, anchor, chunkId, category(source));
    }

    private static List<List<String>> facts(JsonNode node, String label) {
        JsonNode factsNode = node.get("facts");
        if (factsNode == null || !factsNode.isArray() || factsNode.isEmpty()) {
            throw new Day29BenchException(label + ": список facts обязателен "
                    + "и не может быть пустым");
        }
        List<List<String>> facts = new ArrayList<>(factsNode.size());
        for (int groupIndex = 0; groupIndex < factsNode.size(); groupIndex++) {
            JsonNode groupNode = factsNode.get(groupIndex);
            if (groupNode == null || !groupNode.isArray() || groupNode.isEmpty()) {
                throw new Day29BenchException(label + ": группа фактов #"
                        + (groupIndex + 1) + " должна быть непустым массивом");
            }
            List<String> group = new ArrayList<>(groupNode.size());
            for (int alternativeIndex = 0;
                 alternativeIndex < groupNode.size(); alternativeIndex++) {
                JsonNode alternative = groupNode.get(alternativeIndex);
                if (alternative == null || !alternative.isTextual()
                        || alternative.asText().isBlank()) {
                    throw new Day29BenchException(label + ": альтернатива #"
                            + (alternativeIndex + 1) + " в группе фактов #"
                            + (groupIndex + 1) + " должна быть непустой строкой");
                }
                group.add(alternative.asText().strip());
            }
            facts.add(List.copyOf(group));
        }
        return List.copyOf(facts);
    }

    /** Категория вопроса по source: книга, конфиг, код или прочее. */
    public static String category(String source) {
        String value = source == null ? "" : source.toLowerCase(Locale.ROOT);
        if (value.contains("history")) {
            return "book";
        }
        if (value.contains("config-readme")) {
            return "config";
        }
        if (value.contains(".java")) {
            return "code";
        }
        return "other";
    }

    private static JsonNode readObject(Path path) {
        if (path == null) {
            throw new Day29BenchException("Путь к файлу вопросов Дня 29 не задан");
        }
        if (!Files.exists(path)) {
            throw new Day29BenchException("Файл вопросов Дня 29 не найден: " + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new Day29BenchException("Путь к вопросам Дня 29 не является файлом: "
                    + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new Day29BenchException("Не удалось прочитать вопросы Дня 29 " + path
                    + ": " + e.getMessage(), e);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new Day29BenchException("Некорректный JSON в вопросах Дня 29 " + path
                    + ": " + e.getOriginalMessage(), e);
        }
        if (root == null || root.isNull() || !root.isObject()) {
            throw new Day29BenchException("Корень файла вопросов Дня 29 должен быть "
                    + "JSON-объектом: " + path);
        }
        return root;
    }

    private static String requiredText(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()
                || value.asText().isBlank()) {
            throw new Day29BenchException(label + ": поле " + field
                    + " обязательно и не может быть пустым");
        }
        return value.asText().strip();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()
                || value.asText().isBlank()) {
            return "";
        }
        return value.asText().strip();
    }
}
