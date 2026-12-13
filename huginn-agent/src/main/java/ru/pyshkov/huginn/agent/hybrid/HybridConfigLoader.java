package ru.pyshkov.huginn.agent.hybrid;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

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
 * Загружает {@code config/day30/hybrid.json}.
 *
 * <p>Ошибки не пробрасываются наружу: загрузчик возвращает
 * {@link HybridConfig#disabled(String)} с понятной причиной, поэтому приложение
 * стартует и без файла, и с битым конфигом. Заодно проверяются файл запросов
 * (20 запросов, 4 приватных, длинные документы) и сценарии {@code run} /
 * {@code smoke}. Сетевых вызовов нет.</p>
 */
public final class HybridConfigLoader {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Читает конфигурацию.
     *
     * @param path путь к JSON-файлу
     * @return проверенная конфигурация или выключенная заглушка с причиной
     */
    public HybridConfig load(Path path) {
        try {
            return parse(path);
        } catch (Problem e) {
            return HybridConfig.disabled(e.getMessage());
        } catch (RuntimeException e) {
            String message = e.getMessage();
            return HybridConfig.disabled("Не удалось прочитать конфигурацию Дня 30: "
                    + (message == null || message.isBlank()
                    ? e.getClass().getSimpleName() : message));
        }
    }

    private static HybridConfig parse(Path path) {
        JsonNode root = readObject(path, "конфигурации Дня 30");
        JsonNode versionNode = root.get("version");
        int version = HybridConfig.VERSION;
        if (versionNode != null && !versionNode.isNull()) {
            if (!versionNode.isIntegralNumber() || versionNode.asInt() <= 0) {
                throw new Problem("Поле version в конфигурации Дня 30 должно быть "
                        + "положительным целым числом");
            }
            version = versionNode.asInt();
        }
        boolean enabled = requiredBoolean(root, "enabled");
        String localModel = requiredText(root, "localModel");
        int localNumCtx = positiveInt(root, "localNumCtx");
        int localMaxOutputTokens = positiveInt(root, "localMaxOutputTokens");
        String cloudModel = requiredText(root, "cloudModel");
        int cloudMaxOutputTokens = positiveInt(root, "cloudMaxOutputTokens");
        int cloudTimeoutSeconds = positiveInt(root, "cloudTimeoutSeconds");
        int localTimeoutSeconds = positiveInt(root, "localTimeoutSeconds");
        int probeTimeoutMs = positiveInt(root, "probeTimeoutMs");
        int probeCacheMs = nonNegativeInt(root, "probeCacheMs");
        int minAnswerChars = nonNegativeInt(root, "minAnswerChars");
        int budgetReserveTokens = nonNegativeInt(root, "budgetReserveTokens");
        double temperature = nonNegativeDouble(root, "temperature");
        String offlineProbeUrl = requiredText(root, "offlineProbeUrl");
        try {
            java.net.URI.create(offlineProbeUrl);
        } catch (IllegalArgumentException e) {
            throw new Problem("offlineProbeUrl в конфигурации Дня 30 некорректен: "
                    + offlineProbeUrl);
        }
        if (localNumCtx <= localMaxOutputTokens + budgetReserveTokens) {
            throw new Problem("localNumCtx должен быть больше "
                    + "localMaxOutputTokens + budgetReserveTokens: " + localNumCtx);
        }

        Map<String, HybridConfig.Scenario> scenarios = parseScenarios(root);
        HybridConfig config = new HybridConfig(version, enabled, localModel, localNumCtx,
                localMaxOutputTokens, cloudModel, cloudMaxOutputTokens,
                cloudTimeoutSeconds, localTimeoutSeconds, probeTimeoutMs, probeCacheMs,
                minAnswerChars, budgetReserveTokens, temperature, offlineProbeUrl,
                scenarios, null);
        validateQueries(config);
        return config;
    }

    /**
     * Проверяет файл запросов для каждого сценария: 20 запросов, 4 приватных,
     * уникальные id, длинные документы не короче 28 000 знаков, id сценария
     * существуют. Офлайн-блок тоже читается, чтобы ошибка конфига была видна на
     * старте.
     */
    private static void validateQueries(HybridConfig config) {
        HybridQuestionLoader loader = new HybridQuestionLoader();
        Set<String> checkedFiles = new LinkedHashSet<>();
        for (HybridConfig.Scenario scenario : config.scenarios().values()) {
            Path queries = Path.of(scenario.queriesPath());
            List<HybridQuery> all;
            try {
                all = loader.load(queries);
                loader.load(queries, scenario.ids());
                loader.offline(queries);
            } catch (RuntimeException e) {
                throw new Problem("Сценарий " + scenario.id() + ": " + message(e));
            }
            if (checkedFiles.add(scenario.queriesPath())) {
                int longCount = 0;
                for (HybridQuery query : all) {
                    if (query.isLong()) {
                        longCount++;
                        if (query.text().length() < HybridQuestionLoader.MIN_LONG_CHARS) {
                            throw new Problem("Длинный документ " + query.id()
                                    + " короче " + HybridQuestionLoader.MIN_LONG_CHARS
                                    + " знаков: " + query.text().length());
                        }
                    }
                }
                if (longCount == 0) {
                    throw new Problem("В файле запросов Дня 30 нет длинных запросов: "
                            + scenario.queriesPath());
                }
            }
        }
    }

    private static Map<String, HybridConfig.Scenario> parseScenarios(JsonNode root) {
        JsonNode node = root.get("scenarios");
        if (node == null || node.isNull() || !node.isObject() || node.isEmpty()) {
            throw new Problem("Поле scenarios в конфигурации Дня 30 обязательно "
                    + "и не может быть пустым объектом");
        }
        Map<String, HybridConfig.Scenario> scenarios = new LinkedHashMap<>();
        var fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String id = entry.getKey() == null ? "" : entry.getKey().strip();
            if (id.isEmpty()) {
                throw new Problem("Идентификатор сценария Дня 30 не может быть пустым");
            }
            JsonNode item = entry.getValue();
            if (item == null || !item.isObject()) {
                throw new Problem("Сценарий " + id + " должен быть JSON-объектом");
            }
            String queriesPath = filePath(item, "queries", "сценарий " + id);
            String reportPath = filePath(item, "report", "сценарий " + id);
            List<String> ids = ids(item.get("ids"), id);
            scenarios.put(id, new HybridConfig.Scenario(id, queriesPath, reportPath, ids));
        }
        for (String required : List.of(HybridConfig.SCENARIO_RUN,
                HybridConfig.SCENARIO_SMOKE)) {
            if (!scenarios.containsKey(required)) {
                throw new Problem("Сценарий " + required
                        + " обязателен в конфигурации Дня 30");
            }
        }
        return scenarios;
    }

    private static List<String> ids(JsonNode node, String scenario) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isArray() || node.isEmpty()) {
            throw new Problem("Поле ids сценария " + scenario
                    + " должно быть непустым массивом или отсутствовать");
        }
        Set<String> unique = new LinkedHashSet<>();
        List<String> ids = new ArrayList<>(node.size());
        for (int index = 0; index < node.size(); index++) {
            JsonNode value = node.get(index);
            if (value == null || !value.isTextual() || value.asText().isBlank()) {
                throw new Problem("ids сценария " + scenario + ": элемент #"
                        + (index + 1) + " должен быть непустой строкой");
            }
            String id = value.asText().strip();
            if (!unique.add(id)) {
                throw new Problem("ids сценария " + scenario
                        + ": повторяющийся id запроса: " + id);
            }
            ids.add(id);
        }
        return List.copyOf(ids);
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
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()
                || value.asText().isBlank()) {
            throw new Problem("Поле " + field + " в конфигурации Дня 30 обязательно "
                    + "и не может быть пустым");
        }
        return value.asText().strip();
    }

    private static boolean requiredBoolean(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isBoolean()) {
            throw new Problem("Поле " + field + " в конфигурации Дня 30 "
                    + "должно быть true или false");
        }
        return value.asBoolean();
    }

    private static int positiveInt(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isIntegralNumber()) {
            throw new Problem("Поле " + field + " в конфигурации Дня 30 "
                    + "должно быть целым числом");
        }
        int parsed = value.asInt();
        if (parsed <= 0) {
            throw new Problem("Поле " + field + " в конфигурации Дня 30 "
                    + "должно быть положительным: " + parsed);
        }
        return parsed;
    }

    private static int nonNegativeInt(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isIntegralNumber()) {
            throw new Problem("Поле " + field + " в конфигурации Дня 30 "
                    + "должно быть целым числом");
        }
        int parsed = value.asInt();
        if (parsed < 0) {
            throw new Problem("Поле " + field + " в конфигурации Дня 30 "
                    + "не может быть отрицательным: " + parsed);
        }
        return parsed;
    }

    private static double nonNegativeDouble(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isNumber()) {
            throw new Problem("Поле " + field + " в конфигурации Дня 30 "
                    + "должно быть числом");
        }
        double parsed = value.asDouble();
        if (parsed < 0) {
            throw new Problem("Поле " + field + " в конфигурации Дня 30 "
                    + "не может быть отрицательным: " + parsed);
        }
        return parsed;
    }

    private static String filePath(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()
                || value.asText().isBlank()) {
            throw new Problem(label + ": поле " + field
                    + " обязательно и не может быть пустым");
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

    private static String message(Throwable e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    /** Внутренняя ошибка разбора: текст сразу пригоден для статуса. */
    private static final class Problem extends RuntimeException {
        private Problem(String message) {
            super(message);
        }
    }
}
