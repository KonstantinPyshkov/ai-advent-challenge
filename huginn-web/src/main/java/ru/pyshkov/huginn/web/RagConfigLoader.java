package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.rag.RagSearchConfig;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * Загружает и проверяет {@code config/rag.json}.
 *
 * <p>Ошибки не пробрасываются наружу: загрузчик возвращает
 * {@link RagConfig#disabled(String)} с понятной причиной, поэтому приложение
 * стартует и без файла, и с битым конфигом. Сетевых вызовов нет.</p>
 *
 * <p>Проверяются: version, enabled, абсолютные/относительные HTTP(S)-адреса
 * Qdrant и Ollama, непустые модели и стратегия, {@code topK} в диапазоне 1..20,
 * имена коллекций и пути к файлам. Параметры двухэтапного поиска
 * ({@code retrieveTopK}, {@code scoreThreshold}, {@code rrfK}, веса,
 * переформулировка) необязательны: без них берутся дефолты
 * {@link RagSearchConfig#defaults()}, поэтому старый JSON читается как раньше.
 * Пути {@code exactQuestions} и {@code compareResults} тоже необязательны:
 * без них берутся {@link RagConfig#DEFAULT_EXACT_QUESTIONS} и
 * {@link RagConfig#DEFAULT_COMPARE_RESULTS}.</p>
 */
public final class RagConfigLoader {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MIN_TOP_K = 1;
    private static final int MAX_TOP_K = 20;

    /**
     * Читает конфигурацию.
     *
     * @param path путь к JSON-файлу
     * @return проверенная конфигурация или выключенная заглушка с причиной
     */
    public RagConfig load(Path path) {
        try {
            return parse(path);
        } catch (Problem e) {
            return RagConfig.disabled(e.getMessage());
        } catch (RuntimeException e) {
            String message = e.getMessage();
            return RagConfig.disabled("Не удалось прочитать конфигурацию RAG: "
                    + (message == null || message.isBlank() ? e.getClass().getSimpleName() : message));
        }
    }

    private static RagConfig parse(Path path) {
        if (path == null) {
            throw new Problem("Путь к конфигурации RAG не задан");
        }
        Path file = path.toAbsolutePath();
        if (!Files.exists(file)) {
            throw new Problem("Файл конфигурации RAG не найден: " + path);
        }
        if (!Files.isRegularFile(file)) {
            throw new Problem("Путь к конфигурации RAG не является файлом: " + path);
        }
        String json;
        try {
            json = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new Problem("Не удалось прочитать конфигурацию RAG " + path + ": "
                    + e.getMessage());
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new Problem("Некорректный JSON в конфигурации RAG " + path + ": "
                    + e.getOriginalMessage());
        }
        if (root == null || root.isNull() || root.isEmpty()) {
            throw new Problem("Конфигурация RAG пуста: " + path);
        }
        if (!root.isObject()) {
            throw new Problem("Корень конфигурации RAG должен быть JSON-объектом: " + path);
        }

        int version = requiredInt(root, "version");
        if (version <= 0) {
            throw new Problem("version в конфигурации RAG должен быть положительным: " + version);
        }
        boolean enabled = requiredBoolean(root, "enabled");
        String qdrantUrl = httpUrl(root, "qdrantUrl");
        String ollamaUrl = httpUrl(root, "ollamaUrl");
        String embeddingModel = requiredText(root, "embeddingModel");
        String strategy = requiredText(root, "strategy");
        String collection = collection(root, "collection");
        String fixedCollection = collection(root, "fixedCollection");
        int topK = requiredInt(root, "topK");
        if (topK < MIN_TOP_K || topK > MAX_TOP_K) {
            throw new Problem("topK в конфигурации RAG должен быть от " + MIN_TOP_K
                    + " до " + MAX_TOP_K + ", получено " + topK);
        }
        String indexDb = filePath(root, "indexDb");
        String evalQuestions = filePath(root, "evalQuestions");
        String evalResults = filePath(root, "evalResults");
        String exactQuestions = optionalFilePath(root, "exactQuestions",
                RagConfig.DEFAULT_EXACT_QUESTIONS);
        String compareResults = optionalFilePath(root, "compareResults",
                RagConfig.DEFAULT_COMPARE_RESULTS);
        RagSearchConfig search = searchConfig(root, topK);

        return new RagConfig(version, enabled, qdrantUrl, ollamaUrl, embeddingModel,
                strategy, collection, fixedCollection, topK, search.retrieveTopK(),
                search.scoreThreshold(), search.rrfK(), search.vectorWeight(),
                search.lexicalWeight(), search.rewriteTimeoutSeconds(),
                search.rewriteMaxTokens(), indexDb, evalQuestions, evalResults,
                exactQuestions, compareResults, null);
    }

    /** Необязательные параметры поиска: отсутствующие ключи получают дефолты. */
    private static RagSearchConfig searchConfig(JsonNode root, int topK) {
        RagSearchConfig defaults = RagSearchConfig.defaults();
        int retrieveTopK = optionalInt(root, "retrieveTopK", defaults.retrieveTopK());
        double scoreThreshold = optionalDouble(root, "scoreThreshold",
                defaults.scoreThreshold());
        int rrfK = optionalInt(root, "rrfK", defaults.rrfK());
        double vectorWeight = optionalDouble(root, "vectorWeight", defaults.vectorWeight());
        double lexicalWeight = optionalDouble(root, "lexicalWeight", defaults.lexicalWeight());
        int rewriteTimeoutSeconds = optionalInt(root, "rewriteTimeoutSeconds",
                defaults.rewriteTimeoutSeconds());
        int rewriteMaxTokens = optionalInt(root, "rewriteMaxTokens",
                defaults.rewriteMaxTokens());
        try {
            return new RagSearchConfig(retrieveTopK, topK, scoreThreshold, rrfK,
                    vectorWeight, lexicalWeight, rewriteTimeoutSeconds, rewriteMaxTokens);
        } catch (IllegalArgumentException e) {
            throw new Problem("Некорректные параметры поиска RAG: " + e.getMessage());
        }
    }

    private static int optionalInt(JsonNode root, String field, int fallback) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return fallback;
        }
        if (!node.isIntegralNumber()) {
            throw new Problem("Поле " + field + " в конфигурации RAG должно быть целым числом");
        }
        return node.asInt();
    }

    private static double optionalDouble(JsonNode root, String field, double fallback) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return fallback;
        }
        if (!node.isNumber()) {
            throw new Problem("Поле " + field + " в конфигурации RAG должно быть числом");
        }
        double value = node.asDouble();
        if (!Double.isFinite(value)) {
            throw new Problem("Поле " + field + " в конфигурации RAG должно быть конечным числом");
        }
        return value;
    }

    private static String requiredText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || !node.isTextual() || node.asText().isBlank()) {
            throw new Problem("Поле " + field + " в конфигурации RAG обязательно "
                    + "и не может быть пустым");
        }
        return node.asText().strip();
    }

    private static boolean requiredBoolean(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || !node.isBoolean()) {
            throw new Problem("Поле " + field + " в конфигурации RAG должно быть true или false");
        }
        return node.asBoolean();
    }

    private static int requiredInt(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || !node.isIntegralNumber()) {
            throw new Problem("Поле " + field + " в конфигурации RAG должно быть целым числом");
        }
        return node.asInt();
    }

    private static String httpUrl(JsonNode root, String field) {
        String value = requiredText(root, field);
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new Problem("Поле " + field + " в конфигурации RAG содержит "
                    + "некорректный адрес: " + value);
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || uri.getHost() == null) {
            throw new Problem("Поле " + field + " в конфигурации RAG должно быть "
                    + "HTTP(S)-адресом: " + value);
        }
        return value;
    }

    private static String collection(JsonNode root, String field) {
        String value = requiredText(root, field);
        for (int index = 0; index < value.length(); index++) {
            char symbol = value.charAt(index);
            if (Character.isWhitespace(symbol) || symbol == '/'
                    || symbol == '?' || symbol == '#') {
                throw new Problem("Поле " + field + " в конфигурации RAG содержит "
                        + "некорректное имя коллекции: " + value);
            }
        }
        return value;
    }

    /** Необязательный путь к файлу: отсутствующий ключ получает значение по умолчанию. */
    private static String optionalFilePath(JsonNode root, String field, String fallback) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return fallback;
        }
        if (!node.isTextual() || node.asText().isBlank()) {
            throw new Problem("Поле " + field + " в конфигурации RAG должно быть "
                    + "непустым путём к файлу");
        }
        String value = node.asText().strip();
        try {
            Path.of(value);
        } catch (InvalidPathException e) {
            throw new Problem("Поле " + field + " в конфигурации RAG содержит "
                    + "некорректный путь: " + value);
        }
        return value;
    }

    private static String filePath(JsonNode root, String field) {
        String value = requiredText(root, field);
        try {
            Path.of(value);
        } catch (InvalidPathException e) {
            throw new Problem("Поле " + field + " в конфигурации RAG содержит "
                    + "некорректный путь: " + value);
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
