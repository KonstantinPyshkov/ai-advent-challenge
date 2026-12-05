package ru.pyshkov.huginn.agent.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Самотест загрузчика конфигурации RAG-проверки на временных JSON-файлах. */
public final class RagEvalLoaderSelfTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day22-loader");
        try {
            validConfig(root);
            missingChunkId(root);
            emptyChunkId(root);
            wrongQuestionCount(root);
            duplicateId(root);
            emptyAnchor(root);
            emptyFacts(root);
            invalidTopK(root);
            brokenJson(root);
            missingFile(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("RagEvalLoaderSelfTest OK");
    }

    private static void validConfig(Path root) throws IOException {
        Path path = write(root, "valid.json", configNode(10).toString());
        RagEvalConfig config = new RagEvalLoader().load(path);

        require(config.version() == 1, "version: " + config.version());
        require(config.topK() == 5, "topK: " + config.topK());
        require(config.questions().size() == 10,
                "вопросов: " + config.questions().size());
        RagEvalQuestion first = config.questions().get(0);
        require("q1".equals(first.id()), "id: " + first.id());
        require("Вопрос 1?".equals(first.question()), "question: " + first.question());
        require("data/documents/a.md".equals(first.source()), "source: " + first.source());
        require("chunk-1".equals(first.chunkId()), "chunkId: " + first.chunkId());
        require("якорь 1".equals(first.anchor()), "anchor: " + first.anchor());
        require("Ожидание 1".equals(first.expected()), "expected: " + first.expected());
        require(first.facts().size() == 2, "групп фактов: " + first.facts().size());
        require(first.facts().get(0).equals(List.of("факт 1", "альтернатива 1")),
                "факты: " + first.facts());
    }

    private static void missingChunkId(Path root) throws IOException {
        ObjectNode config = configNode(10);
        ((ObjectNode) config.get("questions").get(0)).remove("chunkId");
        Path path = write(root, "missing-chunk-id.json", config.toString());

        RagEvalException error = expectRagEval(() -> new RagEvalLoader().load(path));
        require(error.getMessage().contains("chunkId обязателен"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("q1"), "сообщение без id: " + error.getMessage());
    }

    private static void emptyChunkId(Path root) throws IOException {
        ObjectNode config = configNode(10);
        ((ObjectNode) config.get("questions").get(0)).put("chunkId", " ");
        Path path = write(root, "empty-chunk-id.json", config.toString());

        RagEvalException error = expectRagEval(() -> new RagEvalLoader().load(path));
        require(error.getMessage().contains("chunkId обязателен"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("q1"), "сообщение без id: " + error.getMessage());
    }

    private static void wrongQuestionCount(Path root) throws IOException {
        Path path = write(root, "nine.json", configNode(9).toString());
        RagEvalException error = expectRagEval(() -> new RagEvalLoader().load(path));
        require(error.getMessage().contains("ровно 10"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("9"), "сообщение без числа: " + error.getMessage());
    }

    private static void duplicateId(Path root) throws IOException {
        ObjectNode config = configNode(10);
        ((ObjectNode) config.get("questions").get(1)).put("id", "q1");
        Path path = write(root, "duplicate.json", config.toString());

        RagEvalException error = expectRagEval(() -> new RagEvalLoader().load(path));
        require(error.getMessage().contains("повтор"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("q1"), "сообщение без id: " + error.getMessage());
    }

    private static void emptyAnchor(Path root) throws IOException {
        ObjectNode config = configNode(10);
        ((ObjectNode) config.get("questions").get(0)).put("anchor", " ");
        Path path = write(root, "empty-anchor.json", config.toString());

        RagEvalException error = expectRagEval(() -> new RagEvalLoader().load(path));
        require(error.getMessage().contains("anchor"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("пустым"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("q1"), "сообщение без id: " + error.getMessage());
    }

    private static void emptyFacts(Path root) throws IOException {
        ObjectNode config = configNode(10);
        ObjectNode question = (ObjectNode) config.get("questions").get(0);
        question.putArray("facts");
        Path path = write(root, "empty-facts.json", config.toString());

        RagEvalException error = expectRagEval(() -> new RagEvalLoader().load(path));
        require(error.getMessage().contains("facts"),
                "сообщение: " + error.getMessage());
    }

    private static void invalidTopK(Path root) throws IOException {
        ObjectNode config = configNode(10);
        config.put("topK", 0);
        Path path = write(root, "bad-topk.json", config.toString());

        RagEvalException error = expectRagEval(() -> new RagEvalLoader().load(path));
        require(error.getMessage().contains("topK"),
                "сообщение: " + error.getMessage());
    }

    private static void brokenJson(Path root) throws IOException {
        Path path = write(root, "broken.json", "{\"version\":1,");
        RagEvalException error = expectRagEval(() -> new RagEvalLoader().load(path));
        require(error.getMessage().contains("JSON"),
                "сообщение: " + error.getMessage());
    }

    private static void missingFile(Path root) {
        Path path = root.resolve("missing.json");
        RagEvalException error = expectRagEval(() -> new RagEvalLoader().load(path));
        require(error.getMessage().contains("не найден"),
                "сообщение: " + error.getMessage());
    }

    private static ObjectNode configNode(int questionCount) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("version", 1);
        root.put("topK", 5);
        root.put("unknownRootField", "ignored");
        ArrayNode questions = root.putArray("questions");
        for (int index = 1; index <= questionCount; index++) {
            ObjectNode question = questions.addObject();
            question.put("id", "q" + index);
            question.put("question", "Вопрос " + index + "?");
            question.put("source", "data/documents/a.md");
            question.put("chunkId", "chunk-" + index);
            question.put("anchor", "якорь " + index);
            question.put("expected", "Ожидание " + index);
            question.put("unknownQuestionField", 42);
            ArrayNode facts = question.putArray("facts");
            ArrayNode first = facts.addArray();
            first.add("факт " + index);
            first.add("альтернатива " + index);
            ArrayNode second = facts.addArray();
            second.add("второй " + index);
        }
        return root;
    }

    private static Path write(Path root, String name, String json) throws IOException {
        Path path = root.resolve(name);
        Files.writeString(path, json, StandardCharsets.UTF_8);
        return path;
    }

    private static RagEvalException expectRagEval(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидалась RagEvalException");
        } catch (RagEvalException e) {
            return e;
        }
    }

    private static void deleteRecursively(Path root) throws IOException {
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
