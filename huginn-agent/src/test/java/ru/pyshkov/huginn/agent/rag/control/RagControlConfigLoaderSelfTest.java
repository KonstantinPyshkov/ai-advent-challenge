package ru.pyshkov.huginn.agent.rag.control;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/** Самотест загрузчика конфигурации контрольного прогона. */
public final class RagControlConfigLoaderSelfTest {

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day28-control-config");
        try {
            missing(root);
            valid(root);
            broken(root);
            invalidValues(root);
            realConfig();
        } finally {
            deleteRecursively(root);
        }
        System.out.println("RagControlConfigLoaderSelfTest OK");
    }

    private static void realConfig() {
        Path file = Path.of("config/day28/rag-control.json");
        if (!Files.isRegularFile(file)) {
            return;
        }
        RagControlConfig config = new RagControlConfigLoader().load(file);
        require(config.configured(), "day28 config: " + config.problem());
        require(config.enabled(), "day28 config: enabled");
        require(config.topK() == 5 && config.reducedTopK() == 2,
                "day28 config: topK " + config.topK() + "/" + config.reducedTopK());
        require(config.maxRetries() == 2, "day28 config: maxRetries");
        require(config.maxOutputTokens() == 600, "day28 config: maxOutputTokens");
        require("strict-json-v1".equals(config.schemaVersion()),
                "day28 config: schemaVersion " + config.schemaVersion());
    }

    private static void missing(Path root) {
        RagControlConfig config = new RagControlConfigLoader().load(
                root.resolve("missing.json"));
        require(!config.configured(), "missing: конфиг признан корректным");
        require(!config.enabled(), "missing: конфиг включён");
        require(config.problem() != null && config.problem().contains("не найден"),
                "missing: причина " + config.problem());
    }

    private static void valid(Path root) throws Exception {
        Path file = root.resolve("config/day28/rag-control.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, String.join("\n",
                "{",
                "  \"enabled\": true,",
                "  \"questionsPath\": \"config/day28/rag-eval.json\",",
                "  \"trapsPath\": \"config/day28/rag-traps.json\",",
                "  \"resultsLocal\": \"data/day28/control-local.json\",",
                "  \"resultsCloud\": \"data/day28/control-cloud.json\",",
                "  \"topK\": 5,",
                "  \"reducedTopK\": 2,",
                "  \"maxRetries\": 2,",
                "  \"maxOutputTokens\": 600,",
                "  \"schemaVersion\": \"strict-json-v1\"",
                "}"), StandardCharsets.UTF_8);

        RagControlConfig config = new RagControlConfigLoader().load(file);
        require(config.configured(), "valid: причина " + config.problem());
        require(config.enabled(), "valid: enabled");
        require("config/day28/rag-eval.json".equals(config.questionsPath()),
                "valid: questionsPath " + config.questionsPath());
        require("config/day28/rag-traps.json".equals(config.trapsPath()),
                "valid: trapsPath " + config.trapsPath());
        require("data/day28/control-local.json".equals(config.resultsLocal()),
                "valid: resultsLocal " + config.resultsLocal());
        require("data/day28/control-cloud.json".equals(config.resultsCloud()),
                "valid: resultsCloud " + config.resultsCloud());
        require(config.topK() == 5, "valid: topK " + config.topK());
        require(config.reducedTopK() == 2, "valid: reducedTopK " + config.reducedTopK());
        require(config.maxRetries() == 2, "valid: maxRetries " + config.maxRetries());
        require(config.maxOutputTokens() == 600,
                "valid: maxOutputTokens " + config.maxOutputTokens());
        require("strict-json-v1".equals(config.schemaVersion()),
                "valid: schemaVersion " + config.schemaVersion());
        require("data/day28/control-cloud.json".equals(config.resultsPath("cloud")),
                "valid: resultsPath cloud");
        require("data/day28/control-local.json".equals(config.resultsPath("local")),
                "valid: resultsPath local");
    }

    private static void broken(Path root) throws Exception {
        Path file = root.resolve("broken.json");
        Files.writeString(file, "{", StandardCharsets.UTF_8);
        RagControlConfig config = new RagControlConfigLoader().load(file);
        require(!config.configured(), "broken: конфиг признан корректным");
        require(config.problem() != null && config.problem().contains("JSON"),
                "broken: причина " + config.problem());
    }

    private static void invalidValues(Path root) throws Exception {
        Path file = root.resolve("invalid.json");
        Files.writeString(file, String.join("\n",
                "{",
                "  \"enabled\": true,",
                "  \"questionsPath\": \"q.json\",",
                "  \"trapsPath\": \"t.json\",",
                "  \"resultsLocal\": \"l.json\",",
                "  \"resultsCloud\": \"c.json\",",
                "  \"topK\": 5,",
                "  \"reducedTopK\": 6,",
                "  \"maxRetries\": 2,",
                "  \"maxOutputTokens\": 600,",
                "  \"schemaVersion\": \"strict-json-v1\"",
                "}"), StandardCharsets.UTF_8);
        RagControlConfig config = new RagControlConfigLoader().load(file);
        require(!config.configured(), "invalid: конфиг признан корректным");
        require(config.problem() != null && config.problem().contains("reducedTopK"),
                "invalid: причина " + config.problem());
    }

    private static void deleteRecursively(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
