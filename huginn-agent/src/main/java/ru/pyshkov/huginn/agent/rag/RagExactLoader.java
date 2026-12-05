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
 * Загружает точные вопросы проверки поиска из JSON.
 *
 * <p>Формат: {@code {"version":1,"questions":[...]}}. Требуется ровно
 * {@value #REQUIRED_QUESTIONS} вопроса, уникальные id и непустые
 * question/source/anchor/expected; {@code anchor} должен быть не короче
 * {@value #MIN_ANCHOR_LENGTH} символов. Неизвестные поля игнорируются. Ошибки
 * чтения файла, битый JSON и нарушения формата различаются по тексту;
 * в сообщениях о вопросах есть номер и id.</p>
 */
public final class RagExactLoader {

    /** Обязательное число точных вопросов. */
    public static final int REQUIRED_QUESTIONS = 3;

    /** Минимальная длина фразы-якоря. */
    public static final int MIN_ANCHOR_LENGTH = 8;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Читает и проверяет точные вопросы.
     *
     * @param path путь к JSON-файлу
     * @return проверенные вопросы в порядке файла
     * @throws IllegalArgumentException если путь не задан
     * @throws RagEvalException        если файл не найден, не читается, содержит
     *                                 битый JSON или неверный формат
     */
    public List<RagExactQuestion> load(Path path) {
        if (path == null) {
            throw new IllegalArgumentException("Путь к конфигурации точных вопросов обязателен");
        }
        if (!Files.exists(path)) {
            throw new RagEvalException("Файл конфигурации точных вопросов не найден: " + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new RagEvalException("Путь к конфигурации точных вопросов "
                    + "не является файлом: " + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RagEvalException("Не удалось прочитать файл конфигурации точных вопросов "
                    + path + ": " + e.getMessage(), e);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new RagEvalException("Некорректный JSON в файле конфигурации точных вопросов "
                    + path + ": " + e.getOriginalMessage(), e);
        }
        if (root == null || root.isNull()) {
            throw new RagEvalException("Файл конфигурации точных вопросов пуст: " + path);
        }
        if (!root.isObject()) {
            throw new RagEvalException("Корень конфигурации точных вопросов должен быть "
                    + "JSON-объектом: " + path);
        }
        int version = requiredInt(root, "version", "конфигурация");
        if (version <= 0) {
            throw new RagEvalException("version должен быть положительным: " + version);
        }
        JsonNode questionsNode = root.get("questions");
        if (questionsNode == null || !questionsNode.isArray()) {
            throw new RagEvalException(
                    "В конфигурации точных вопросов отсутствует массив questions");
        }
        List<RagExactQuestion> questions = new ArrayList<>(questionsNode.size());
        Set<String> ids = new LinkedHashSet<>();
        for (int index = 0; index < questionsNode.size(); index++) {
            questions.add(parseQuestion(questionsNode.get(index), index, ids));
        }
        if (questions.size() != REQUIRED_QUESTIONS) {
            throw new RagEvalException("Конфигурация точных вопросов должна содержать ровно "
                    + REQUIRED_QUESTIONS + " вопросов, найдено " + questions.size());
        }
        return List.copyOf(questions);
    }

    private static RagExactQuestion parseQuestion(JsonNode node, int index, Set<String> ids) {
        String position = "вопрос #" + (index + 1);
        if (node == null || !node.isObject()) {
            throw new RagEvalException(position + ": должен быть JSON-объектом");
        }
        String id = requiredText(node, "id", position);
        String label = position + " (id " + id + ")";
        String question = requiredText(node, "question", label);
        String source = requiredText(node, "source", label);
        String anchor = requiredText(node, "anchor", label);
        String expected = requiredText(node, "expected", label);
        if (anchor.length() < MIN_ANCHOR_LENGTH) {
            throw new RagEvalException(label + ": anchor должен быть не короче "
                    + MIN_ANCHOR_LENGTH + " символов, длина " + anchor.length());
        }
        if (!ids.add(id)) {
            throw new RagEvalException(label + ": повторяющийся id вопроса");
        }
        return new RagExactQuestion(id, question, source, anchor, expected);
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
