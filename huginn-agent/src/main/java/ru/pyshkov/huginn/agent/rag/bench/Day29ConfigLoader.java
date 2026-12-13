package ru.pyshkov.huginn.agent.rag.bench;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.rag.RagPromptBuilder;
import ru.pyshkov.huginn.agent.rag.RagText;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Загружает {@code config/day29/rag-bench.json}.
 *
 * <p>Ошибки не пробрасываются наружу: загрузчик возвращает
 * {@link Day29Config#disabled(String)} с понятной причиной, поэтому приложение
 * стартует и без файла, и с битым конфигом. Сетевых вызовов нет.</p>
 *
 * <p>Проверяются: 7 вариантов, уникальные id, известный шаблон, положительный
 * {@code numCtx}, сценарии {@code full}/{@code demo}, существование demo-ID в
 * файле вопросов. Все шаблоны получают точную фразу отказа
 * {@link RagPromptBuilder#CITATIONS_REFUSAL} и должны описывать JSON-схему.</p>
 */
public final class Day29ConfigLoader {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String REFUSAL_PLACEHOLDER = "{{refusal}}";

    /**
     * Читает конфигурацию.
     *
     * @param path путь к JSON-файлу
     * @return проверенная конфигурация или выключенная заглушка с причиной
     */
    public Day29Config load(Path path) {
        try {
            return parse(path);
        } catch (Problem e) {
            return Day29Config.disabled(e.getMessage());
        } catch (RuntimeException e) {
            String message = e.getMessage();
            return Day29Config.disabled("Не удалось прочитать конфигурацию Дня 29: "
                    + (message == null || message.isBlank()
                    ? e.getClass().getSimpleName() : message));
        }
    }

    private static Day29Config parse(Path path) {
        JsonNode root = readObject(path, "конфигурации Дня 29");
        JsonNode versionNode = root.get("version");
        if (versionNode != null && !versionNode.isNull()) {
            if (!versionNode.isIntegralNumber() || versionNode.asInt() <= 0) {
                throw new Problem("Поле version в конфигурации Дня 29 должно быть "
                        + "положительным целым числом");
            }
        }
        boolean enabled = requiredBoolean(root, "enabled");
        String questionsPath = filePath(root, "questionsPath");
        String defaultScenario = requiredText(root, "defaultScenario");
        int topK = positiveInt(root, "topK");
        int maxOutputTokens = positiveInt(root, "maxOutputTokens");
        String keepAlive = requiredText(root, "keepAlive");
        long memoryBudget = positiveLong(root, "memoryBudgetBytes");
        if (topK > 100) {
            throw new Problem("topK слишком велик: " + topK);
        }

        List<String> questionIds = readQuestionIds(Path.of(questionsPath));
        if (questionIds.isEmpty()) {
            throw new Problem("Файл вопросов Дня 29 пуст: " + questionsPath);
        }

        Map<String, Day29Template> templates = parseTemplates(root);
        List<Day29Variant> variants = parseVariants(root, templates);
        Map<String, Day29Config.Scenario> scenarios =
                parseScenarios(root, questionIds, defaultScenario);
        for (Day29Variant variant : variants) {
            if (variant.numCtx() <= maxOutputTokens) {
                throw new Problem("numCtx варианта " + variant.id() + " должен быть больше "
                        + "maxOutputTokens: " + variant.numCtx() + " <= " + maxOutputTokens);
            }
        }

        return new Day29Config(enabled, questionsPath, defaultScenario, topK,
                maxOutputTokens, keepAlive, memoryBudget, questionIds.size(),
                scenarios, templates, variants, null);
    }

    private static Map<String, Day29Template> parseTemplates(JsonNode root) {
        JsonNode node = root.get("templates");
        if (node == null || node.isNull() || !node.isObject() || node.isEmpty()) {
            throw new Problem("Поле templates в конфигурации Дня 29 обязательно "
                    + "и не может быть пустым объектом");
        }
        Map<String, Day29Template> templates = new LinkedHashMap<>();
        var fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String id = entry.getKey() == null ? "" : entry.getKey().strip();
            if (id.isEmpty()) {
                throw new Problem("Идентификатор шаблона Дня 29 не может быть пустым");
            }
            JsonNode item = entry.getValue();
            if (item == null || !item.isObject()) {
                throw new Problem("Шаблон " + id + " должен быть JSON-объектом");
            }
            String name = requiredText(item, "name", "шаблон " + id);
            String instructions = requiredText(item, "instructions", "шаблон " + id);
            instructions = withRefusal(instructions);
            if (!instructions.contains("\"answer\"")
                    || !instructions.contains("\"sources\"")
                    || !instructions.contains("\"citations\"")
                    || !instructions.contains("chunkId")) {
                throw new Problem("Шаблон " + id + " должен описывать JSON-схему "
                        + "с answer, sources, citations и chunkId");
            }
            templates.put(id, new Day29Template(id, name, instructions));
        }
        return templates;
    }

    private static List<Day29Variant> parseVariants(JsonNode root,
                                                    Map<String, Day29Template> templates) {
        JsonNode node = root.get("variants");
        if (node == null || node.isNull() || !node.isArray()) {
            throw new Problem("Поле variants в конфигурации Дня 29 должно быть массивом");
        }
        if (node.size() != Day29Config.REQUIRED_VARIANTS) {
            throw new Problem("Матрица Дня 29 требует ровно "
                    + Day29Config.REQUIRED_VARIANTS + " вариантов, найдено " + node.size());
        }
        Set<String> ids = new LinkedHashSet<>();
        List<Day29Variant> variants = new ArrayList<>(node.size());
        for (int index = 0; index < node.size(); index++) {
            JsonNode item = node.get(index);
            String position = "вариант #" + (index + 1);
            if (item == null || !item.isObject()) {
                throw new Problem(position + " должен быть JSON-объектом");
            }
            String id = requiredText(item, "id", position);
            if (!ids.add(id)) {
                throw new Problem(position + ": повторяющийся id варианта: " + id);
            }
            String label = requiredText(item, "label", "вариант " + id);
            String model = requiredText(item, "model", "вариант " + id);
            String quantization = requiredText(item, "quantization", "вариант " + id);
            int numCtx = positiveInt(item, "numCtx", "вариант " + id);
            String template = requiredText(item, "template", "вариант " + id);
            if (!templates.containsKey(template)) {
                throw new Problem("Вариант " + id + " ссылается на неизвестный шаблон: "
                        + template);
            }
            variants.add(new Day29Variant(id, label, model, quantization, numCtx, template));
        }
        return List.copyOf(variants);
    }

    private static Map<String, Day29Config.Scenario> parseScenarios(
            JsonNode root, List<String> questionIds, String defaultScenario) {
        JsonNode node = root.get("scenarios");
        if (node == null || node.isNull() || !node.isObject() || node.isEmpty()) {
            throw new Problem("Поле scenarios в конфигурации Дня 29 обязательно "
                    + "и не может быть пустым объектом");
        }
        Map<String, Day29Config.Scenario> scenarios = new LinkedHashMap<>();
        for (String required : List.of(Day29Config.SCENARIO_FULL,
                Day29Config.SCENARIO_DEMO)) {
            JsonNode item = node.get(required);
            if (item == null || item.isNull() || !item.isObject()) {
                throw new Problem("Сценарий " + required + " обязателен в конфигурации Дня 29");
            }
            scenarios.put(required, parseScenario(required, item, questionIds));
        }
        if (!scenarios.containsKey(defaultScenario)) {
            throw new Problem("defaultScenario ссылается на неизвестный сценарий: "
                    + defaultScenario);
        }
        return scenarios;
    }

    private static Day29Config.Scenario parseScenario(String id, JsonNode node,
                                                      List<String> questionIds) {
        String resultsPath = filePath(node, "resultsPath", "сценарий " + id);
        String selectedPath = optionalFilePath(node, "selectedPath", "сценарий " + id);
        if (Day29Config.SCENARIO_FULL.equals(id) && selectedPath == null) {
            throw new Problem("Сценарий full должен задавать selectedPath");
        }
        JsonNode idsNode = node.get("questionIds");
        List<String> subset = null;
        if (idsNode != null && !idsNode.isNull()) {
            if (!idsNode.isArray() || idsNode.isEmpty()) {
                throw new Problem("questionIds сценария " + id
                        + " должен быть непустым массивом или null");
            }
            Set<String> unique = new LinkedHashSet<>();
            List<String> parsed = new ArrayList<>(idsNode.size());
            for (int index = 0; index < idsNode.size(); index++) {
                JsonNode value = idsNode.get(index);
                if (value == null || !value.isTextual() || value.asText().isBlank()) {
                    throw new Problem("questionIds сценария " + id + ": элемент #"
                            + (index + 1) + " должен быть непустой строкой");
                }
                String questionId = value.asText().strip();
                if (!unique.add(questionId)) {
                    throw new Problem("questionIds сценария " + id
                            + ": повторяющийся id вопроса: " + questionId);
                }
                if (!questionIds.contains(questionId)) {
                    throw new Problem("Сценарий " + id + " ссылается на неизвестный вопрос: "
                            + questionId);
                }
                parsed.add(questionId);
            }
            subset = List.copyOf(parsed);
        }
        if (Day29Config.SCENARIO_DEMO.equals(id) && (subset == null || subset.isEmpty())) {
            throw new Problem("Сценарий demo должен задавать непустой questionIds");
        }
        return new Day29Config.Scenario(id, subset, resultsPath, selectedPath);
    }

    /** Список id вопросов из файла; полный разбор делает Day29QuestionLoader. */
    private static List<String> readQuestionIds(Path path) {
        JsonNode root = readObject(path, "файла вопросов Дня 29");
        JsonNode array = root.get("questions");
        if (array == null || !array.isArray()) {
            throw new Problem("В файле вопросов Дня 29 отсутствует массив questions: " + path);
        }
        Set<String> ids = new LinkedHashSet<>();
        List<String> result = new ArrayList<>(array.size());
        for (int index = 0; index < array.size(); index++) {
            JsonNode item = array.get(index);
            String position = "вопрос #" + (index + 1);
            if (item == null || !item.isObject()) {
                throw new Problem(position + " файла вопросов Дня 29 должен быть JSON-объектом");
            }
            String id = requiredText(item, "id", position);
            if (!ids.add(id)) {
                throw new Problem(position + " файла вопросов Дня 29: повторяющийся id: " + id);
            }
            result.add(id);
        }
        return List.copyOf(result);
    }

    /** Подставляет точную фразу отказа; без плейсхолдера дописывает правило. */
    static String withRefusal(String instructions) {
        String value = instructions == null ? "" : instructions;
        String refusal = RagPromptBuilder.CITATIONS_REFUSAL;
        value = value.replace(REFUSAL_PLACEHOLDER, refusal);
        if (!RagText.contains(value, refusal)) {
            value = value + "\nЕсли прямого ответа во фрагментах нет, верни ровно: \""
                    + refusal + "\"";
        }
        return value;
    }

    private static JsonNode readObject(Path path, String what) {
        if (path == null) {
            throw new Problem("Путь к " + what + " не задан");
        }
        if (!Files.exists(path)) {
            throw new Problem("Файл " + what + " не найден: " + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new Problem("Путь к " + what + " не является файлом: " + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new Problem("Не удалось прочитать " + what + " " + path + ": "
                    + e.getMessage());
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new Problem("Некорректный JSON в " + what + " " + path + ": "
                    + e.getOriginalMessage());
        }
        if (root == null || root.isNull() || !root.isObject()) {
            throw new Problem("Корень " + what + " должен быть JSON-объектом: " + path);
        }
        return root;
    }

    private static String requiredText(JsonNode node, String field) {
        return requiredText(node, field, "конфигурация Дня 29");
    }

    private static String requiredText(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()
                || value.asText().isBlank()) {
            throw new Problem(label + ": поле " + field
                    + " обязательно и не может быть пустым");
        }
        return value.asText().strip();
    }

    private static boolean requiredBoolean(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isBoolean()) {
            throw new Problem("Поле " + field + " в конфигурации Дня 29 "
                    + "должно быть true или false");
        }
        return value.asBoolean();
    }

    private static int positiveInt(JsonNode node, String field) {
        return positiveInt(node, field, "конфигурация Дня 29");
    }

    private static int positiveInt(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isIntegralNumber()) {
            throw new Problem(label + ": поле " + field + " должно быть целым числом");
        }
        int parsed = value.asInt();
        if (parsed <= 0) {
            throw new Problem(label + ": поле " + field + " должно быть положительным: "
                    + parsed);
        }
        return parsed;
    }

    private static long positiveLong(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isIntegralNumber()) {
            throw new Problem("Поле " + field + " в конфигурации Дня 29 "
                    + "должно быть целым числом");
        }
        long parsed = value.asLong();
        if (parsed <= 0) {
            throw new Problem("Поле " + field + " в конфигурации Дня 29 "
                    + "должно быть положительным: " + parsed);
        }
        return parsed;
    }

    private static String filePath(JsonNode node, String field) {
        return filePath(node, field, "конфигурация Дня 29");
    }

    private static String filePath(JsonNode node, String field, String label) {
        String value = requiredText(node, field, label);
        try {
            Path.of(value);
        } catch (InvalidPathException e) {
            throw new Problem(label + ": поле " + field
                    + " содержит некорректный путь: " + value);
        }
        return value;
    }

    private static String optionalFilePath(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new Problem(label + ": поле " + field + " должно быть непустой строкой");
        }
        String text = value.asText().strip();
        try {
            Path.of(text);
        } catch (InvalidPathException e) {
            throw new Problem(label + ": поле " + field
                    + " содержит некорректный путь: " + text);
        }
        return text;
    }

    /** Внутренняя ошибка разбора: текст сразу пригоден для статуса. */
    private static final class Problem extends RuntimeException {
        private Problem(String message) {
            super(message);
        }
    }

}
