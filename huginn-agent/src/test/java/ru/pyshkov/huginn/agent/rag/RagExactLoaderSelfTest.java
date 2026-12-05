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

/** Самотест загрузчика точных вопросов на временных JSON-файлах. */
public final class RagExactLoaderSelfTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day23-exact");
        try {
            validConfig(root);
            wrongQuestionCount(root, 2);
            wrongQuestionCount(root, 4);
            duplicateId(root);
            emptyFields(root);
            shortAnchor(root);
            brokenJson(root);
            missingFile(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("RagExactLoaderSelfTest OK");
    }

    private static void validConfig(Path root) throws IOException {
        Path path = write(root, "valid.json", configNode(3).toString());
        List<RagExactQuestion> questions = new RagExactLoader().load(path);

        require(questions.size() == 3, "вопросов: " + questions.size());
        RagExactQuestion first = questions.get(0);
        require("x1".equals(first.id()), "id: " + first.id());
        require("Вопрос 1?".equals(first.question()), "question: " + first.question());
        require("data/documents/a.md".equals(first.source()), "source: " + first.source());
        require("якорь номер 1".equals(first.anchor()), "anchor: " + first.anchor());
        require("Ожидание 1".equals(first.expected()), "expected: " + first.expected());
        require(questions.get(2).id().equals("x3"), "порядок вопросов");
    }

    private static void wrongQuestionCount(Path root, int count) throws IOException {
        Path path = write(root, "count-" + count + ".json",
                configNode(count).toString());
        RagEvalException error = expectRagEval(() -> new RagExactLoader().load(path));
        require(error.getMessage().contains("ровно 3"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains(String.valueOf(count)),
                "сообщение без числа: " + error.getMessage());
    }

    private static void duplicateId(Path root) throws IOException {
        ObjectNode config = configNode(3);
        ((ObjectNode) config.get("questions").get(1)).put("id", "x1");
        Path path = write(root, "duplicate.json", config.toString());

        RagEvalException error = expectRagEval(() -> new RagExactLoader().load(path));
        require(error.getMessage().contains("повтор"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("x1"),
                "сообщение без id: " + error.getMessage());
    }

    private static void emptyFields(Path root) throws IOException {
        for (String field : List.of("id", "question", "source", "anchor", "expected")) {
            ObjectNode config = configNode(3);
            ((ObjectNode) config.get("questions").get(0)).put(field, " ");
            Path path = write(root, "empty-" + field + ".json", config.toString());

            RagEvalException error = expectRagEval(() -> new RagExactLoader().load(path));
            require(error.getMessage().contains(field),
                    "сообщение: " + error.getMessage());
            require(error.getMessage().contains("x1") || field.equals("id"),
                    "сообщение без id: " + error.getMessage());
        }
    }

    private static void shortAnchor(Path root) throws IOException {
        ObjectNode config = configNode(3);
        ((ObjectNode) config.get("questions").get(1)).put("anchor", "коротко");
        Path path = write(root, "short-anchor.json", config.toString());

        RagEvalException error = expectRagEval(() -> new RagExactLoader().load(path));
        require(error.getMessage().contains("anchor"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("8"),
                "сообщение без лимита: " + error.getMessage());
        require(error.getMessage().contains("x2"),
                "сообщение без id: " + error.getMessage());
    }

    private static void brokenJson(Path root) throws IOException {
        Path path = write(root, "broken.json", "{\"version\":1,");
        RagEvalException error = expectRagEval(() -> new RagExactLoader().load(path));
        require(error.getMessage().contains("JSON"),
                "сообщение: " + error.getMessage());
    }

    private static void missingFile(Path root) {
        Path path = root.resolve("missing.json");
        RagEvalException error = expectRagEval(() -> new RagExactLoader().load(path));
        require(error.getMessage().contains("не найден"),
                "сообщение: " + error.getMessage());
    }

    private static ObjectNode configNode(int questionCount) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("version", 1);
        root.put("unknownRootField", "ignored");
        ArrayNode questions = root.putArray("questions");
        for (int index = 1; index <= questionCount; index++) {
            ObjectNode question = questions.addObject();
            question.put("id", "x" + index);
            question.put("question", "Вопрос " + index + "?");
            question.put("source", "data/documents/a.md");
            question.put("anchor", "якорь номер " + index);
            question.put("expected", "Ожидание " + index);
            question.put("unknownQuestionField", 42);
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
