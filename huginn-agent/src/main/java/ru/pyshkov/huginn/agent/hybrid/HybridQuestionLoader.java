package ru.pyshkov.huginn.agent.hybrid;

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
import java.util.Map;
import java.util.Set;

/**
 * Загружает запросы Дня 30 из {@code config/day30/queries.json}.
 *
 * <p>Длинные запросы собираются из документа: заголовок, затем разделы с
 * пунктами сквозной нумерации и инъекциями. Загрузчик проверяет уникальность
 * id, ровно 20 запросов прогона, не менее четырёх приватных, минимальную длину
 * длинных документов и наличие нужных id у сценария. Офлайн-блок читается
 * отдельно и в счётчики прогона не входит.</p>
 */
public final class HybridQuestionLoader {

    /** Сколько запросов должно быть в файле прогона. */
    public static final int REQUIRED_QUERIES = 20;
    /** Сколько приватных запросов должно быть минимум. */
    public static final int REQUIRED_PRIVATE = 4;
    /** Минимальная длина длинного документа. */
    public static final int MIN_LONG_CHARS = 28_000;
    /** Сколько запросов в офлайн-блоке. */
    public static final int OFFLINE_QUERIES = 2;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> CATEGORIES = Set.of("simple", "private",
            "complex", "long", "strict");

    /**
     * Читает все запросы прогона.
     *
     * @param path путь к JSON
     * @return запросы в порядке файла
     */
    public List<HybridQuery> load(Path path) {
        JsonNode root = readObject(path);
        JsonNode array = root.get("questions");
        if (array == null || !array.isArray()) {
            throw new IllegalArgumentException("В файле запросов Дня 30 отсутствует "
                    + "массив questions: " + path);
        }
        if (array.size() != REQUIRED_QUERIES) {
            throw new IllegalArgumentException("Файл запросов Дня 30 должен содержать "
                    + REQUIRED_QUERIES + " запросов, найдено " + array.size());
        }
        Set<String> ids = new LinkedHashSet<>();
        List<HybridQuery> queries = new ArrayList<>(array.size());
        int privateCount = 0;
        for (int index = 0; index < array.size(); index++) {
            HybridQuery query = parseQuery(array.get(index), index, ids, "вопрос");
            if ("private".equals(query.category())) {
                privateCount++;
            }
            queries.add(query);
        }
        if (privateCount < REQUIRED_PRIVATE) {
            throw new IllegalArgumentException("В файле запросов Дня 30 должно быть "
                    + "не менее " + REQUIRED_PRIVATE + " приватных запросов, найдено "
                    + privateCount);
        }
        return List.copyOf(queries);
    }

    /**
     * Читает все запросы и возвращает подмножество в заданном порядке.
     *
     * @param path путь к JSON
     * @param ids  идентификаторы в нужном порядке; {@code null} — все запросы
     * @return выбранные запросы
     */
    public List<HybridQuery> load(Path path, List<String> ids) {
        List<HybridQuery> all = load(path);
        if (ids == null) {
            return all;
        }
        Map<String, HybridQuery> byId = new LinkedHashMap<>();
        for (HybridQuery query : all) {
            byId.put(query.id(), query);
        }
        List<HybridQuery> selected = new ArrayList<>(ids.size());
        for (String id : ids) {
            String value = id == null ? "" : id.strip();
            HybridQuery query = byId.get(value);
            if (query == null) {
                throw new IllegalArgumentException("Запрос не найден в файле Дня 30: " + id);
            }
            selected.add(query);
        }
        return List.copyOf(selected);
    }

    /**
     * Читает офлайн-блок: запросы, которые не входят в счётчики прогона.
     *
     * @param path путь к JSON
     * @return офлайн-запросы в порядке файла; пустой список, если блока нет
     */
    public List<HybridQuery> offline(Path path) {
        JsonNode root = readObject(path);
        JsonNode array = root.get("offline");
        if (array == null || array.isNull()) {
            return List.of();
        }
        if (!array.isArray()) {
            throw new IllegalArgumentException("Блок offline в файле запросов Дня 30 "
                    + "должен быть массивом");
        }
        if (array.size() != OFFLINE_QUERIES) {
            throw new IllegalArgumentException("Блок offline должен содержать ровно "
                    + OFFLINE_QUERIES + " запроса, найдено " + array.size());
        }
        Set<String> ids = new LinkedHashSet<>();
        List<HybridQuery> queries = new ArrayList<>(array.size());
        for (int index = 0; index < array.size(); index++) {
            queries.add(parseQuery(array.get(index), index, ids, "офлайн-вопрос"));
        }
        return List.copyOf(queries);
    }

    private static HybridQuery parseQuery(JsonNode node, int index, Set<String> ids,
                                          String what) {
        String position = what + " #" + (index + 1);
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException(position + " должен быть JSON-объектом");
        }
        String id = requiredText(node, "id", position);
        String label = position + " (id " + id + ")";
        if (!ids.add(id)) {
            throw new IllegalArgumentException(label + ": повторяющийся id");
        }
        String category = requiredText(node, "category", label);
        if (!CATEGORIES.contains(category)) {
            throw new IllegalArgumentException(label + ": неизвестная категория "
                    + category + ", допустимы simple, private, complex, long, strict");
        }
        String question = requiredText(node, "question", label);
        HybridExpect expect = expect(node.get("expect"), label);
        String text = "long".equals(category)
                ? longText(node, label, question)
                : question;
        return new HybridQuery(id, category, question, text, expect);
    }

    private static HybridExpect expect(JsonNode node, String label) {
        if (node == null || node.isNull()) {
            return HybridExpect.any();
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException(label + ": поле expect должно быть "
                    + "JSON-объектом");
        }
        String route = optionalText(node, "route");
        String format = optionalText(node, "format");
        List<String> keys = stringArray(node.get("keys"), label, "keys");
        Integer arraySize = optionalInt(node, "arraySize", label);
        String signature = optionalText(node, "signature");
        Integer steps = optionalInt(node, "steps", label);
        JsonNode minNode = node.get("minChars");
        int minChars = 1;
        if (minNode != null && !minNode.isNull()) {
            if (!minNode.isIntegralNumber() || minNode.asInt() < 0) {
                throw new IllegalArgumentException(label + ": поле minChars должно быть "
                        + "неотрицательным целым числом");
            }
            minChars = minNode.asInt();
        }
        return new HybridExpect(route, facts(node.get("facts"), label), format, keys,
                arraySize, signature, steps, minChars);
    }

    private static List<List<String>> facts(JsonNode node, String label) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException(label + ": поле facts должно быть "
                    + "массивом групп");
        }
        List<List<String>> groups = new ArrayList<>(node.size());
        for (int groupIndex = 0; groupIndex < node.size(); groupIndex++) {
            JsonNode groupNode = node.get(groupIndex);
            if (groupNode == null || !groupNode.isArray() || groupNode.isEmpty()) {
                throw new IllegalArgumentException(label + ": группа фактов #"
                        + (groupIndex + 1) + " должна быть непустым массивом");
            }
            List<String> group = new ArrayList<>(groupNode.size());
            for (int index = 0; index < groupNode.size(); index++) {
                JsonNode value = groupNode.get(index);
                if (value == null || !value.isTextual() || value.asText().isBlank()) {
                    throw new IllegalArgumentException(label + ": альтернатива #"
                            + (index + 1) + " в группе фактов #" + (groupIndex + 1)
                            + " должна быть непустой строкой");
                }
                group.add(value.asText().strip());
            }
            groups.add(List.copyOf(group));
        }
        return List.copyOf(groups);
    }

    private static List<String> stringArray(JsonNode node, String label, String field) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException(label + ": поле " + field
                    + " должно быть массивом строк");
        }
        List<String> values = new ArrayList<>(node.size());
        for (int index = 0; index < node.size(); index++) {
            JsonNode value = node.get(index);
            if (value == null || !value.isTextual() || value.asText().isBlank()) {
                throw new IllegalArgumentException(label + ": элемент #" + (index + 1)
                        + " поля " + field + " должен быть непустой строкой");
            }
            values.add(value.asText().strip());
        }
        return List.copyOf(values);
    }

    /**
     * Собирает полный текст длинного документа по разделу 4.2 задания.
     *
     * <p>Пункты идут сквозной нумерацией по кругу из шаблонов, инъекции
     * добавляются в конец указанных разделов. Полный текст отправляется как
     * сообщение пользователя, вопрос — в конце после пустой строки.</p>
     */
    private static String longText(JsonNode node, String label, String question) {
        JsonNode document = node.get("document");
        if (document == null || !document.isObject()) {
            throw new IllegalArgumentException(label + ": для категории long обязателен "
                    + "объект document");
        }
        String title = requiredText(document, "title", label + ", document");
        int sections = positiveInt(document, "sections", label + ", document");
        int clausesPerSection = positiveInt(document, "clausesPerSection",
                label + ", document");
        JsonNode clausesNode = document.get("clauses");
        if (clausesNode == null || !clausesNode.isArray() || clausesNode.isEmpty()) {
            throw new IllegalArgumentException(label + ": document.clauses должен быть "
                    + "непустым массивом шаблонов");
        }
        List<String> clauses = new ArrayList<>(clausesNode.size());
        for (int index = 0; index < clausesNode.size(); index++) {
            JsonNode value = clausesNode.get(index);
            if (value == null || !value.isTextual() || value.asText().isBlank()) {
                throw new IllegalArgumentException(label + ": шаблон пункта #"
                        + (index + 1) + " должен быть непустой строкой");
            }
            clauses.add(value.asText().strip());
        }
        Map<Integer, List<String>> injections = injections(document.get("inject"), label,
                sections);

        StringBuilder text = new StringBuilder(40_000);
        text.append(title).append("\n\n");
        int number = 0;
        for (int section = 1; section <= sections; section++) {
            text.append("Раздел ").append(section).append(". ").append(title)
                    .append('\n');
            for (int clause = 1; clause <= clausesPerSection; clause++) {
                String template = clauses.get(number % clauses.size());
                number++;
                text.append(number).append(". ").append(template).append('\n');
            }
            for (String injection : injections.getOrDefault(section, List.of())) {
                text.append("- ").append(injection).append('\n');
            }
            text.append('\n');
        }
        text.append("Вопрос: ").append(question);
        String result = text.toString();
        if (result.length() < MIN_LONG_CHARS) {
            throw new IllegalArgumentException(label + ": длинный документ короче "
                    + MIN_LONG_CHARS + " знаков: " + result.length()
                    + ". Увеличьте sections, clausesPerSection или шаблоны пунктов");
        }
        return result;
    }

    private static Map<Integer, List<String>> injections(JsonNode node, String label,
                                                         int sections) {
        if (node == null || node.isNull()) {
            return Map.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException(label + ": document.inject должен быть "
                    + "массивом");
        }
        Map<Integer, List<String>> result = new LinkedHashMap<>();
        for (int index = 0; index < node.size(); index++) {
            JsonNode item = node.get(index);
            if (item == null || !item.isObject()) {
                throw new IllegalArgumentException(label + ": инъекция #" + (index + 1)
                        + " должна быть JSON-объектом");
            }
            int section = positiveInt(item, "section", label + ", инъекция #"
                    + (index + 1));
            if (section > sections) {
                throw new IllegalArgumentException(label + ": инъекция #" + (index + 1)
                        + " ссылается на раздел " + section + " из " + sections);
            }
            String text = requiredText(item, "text", label + ", инъекция #"
                    + (index + 1));
            result.computeIfAbsent(section, key -> new ArrayList<>()).add(text);
        }
        return result;
    }

    private static JsonNode readObject(Path path) {
        if (path == null) {
            throw new IllegalArgumentException("Путь к файлу запросов Дня 30 не задан");
        }
        if (!Files.exists(path)) {
            throw new IllegalArgumentException("Файл запросов Дня 30 не найден: " + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("Путь к запросам Дня 30 не является "
                    + "файлом: " + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("Не удалось прочитать запросы Дня 30 "
                    + path + ": " + e.getMessage(), e);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Некорректный JSON в запросах Дня 30 "
                    + path + ": " + e.getOriginalMessage(), e);
        }
        if (root == null || root.isNull() || !root.isObject()) {
            throw new IllegalArgumentException("Корень файла запросов Дня 30 должен быть "
                    + "JSON-объектом: " + path);
        }
        return root;
    }

    private static String requiredText(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()
                || value.asText().isBlank()) {
            throw new IllegalArgumentException(label + ": поле " + field
                    + " обязательно и не может быть пустым");
        }
        return value.asText().strip();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()
                || value.asText().isBlank()) {
            return null;
        }
        return value.asText().strip();
    }

    private static int positiveInt(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isIntegralNumber()) {
            throw new IllegalArgumentException(label + ": поле " + field
                    + " должно быть целым числом");
        }
        int parsed = value.asInt();
        if (parsed <= 0) {
            throw new IllegalArgumentException(label + ": поле " + field
                    + " должно быть положительным: " + parsed);
        }
        return parsed;
    }

    private static Integer optionalInt(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isIntegralNumber() || value.asInt() <= 0) {
            throw new IllegalArgumentException(label + ": поле " + field
                    + " должно быть положительным целым числом");
        }
        return value.asInt();
    }
}
