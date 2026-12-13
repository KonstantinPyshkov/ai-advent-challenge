package ru.pyshkov.huginn.agent.rag.bench;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Самотест загрузчика вопросов Дня 29. */
public final class Day29QuestionLoaderSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        realQuestions();
        Path root = Files.createTempDirectory("day29-questions");
        try {
            withoutTraps(root);
            duplicateId(root);
            emptyFacts(root);
            missingFile(root.resolve("absent.json"));
        } finally {
            deleteRecursively(root);
        }
        System.out.println("Day29QuestionLoaderSelfTest OK");
    }

    private static void realQuestions() {
        Path path = Path.of("config/day29/rag-eval.json");
        require(Files.isRegularFile(path), "config/day29/rag-eval.json не создан");
        Day29QuestionLoader loader = new Day29QuestionLoader();
        List<Day29Question> all = loader.load(path);
        require(all.size() == 10, "вопросов: " + all.size());
        require("elena-kopeika".equals(all.get(0).id()), "первый id: "
                + all.get(0).id());
        for (Day29Question question : all) {
            require(!question.question().isBlank(), "пустой вопрос " + question.id());
            require(!question.facts().isEmpty(), "нет фактов " + question.id());
            require(!question.category().isBlank(), "нет категории " + question.id());
        }
        List<Day29Question> demo = loader.load(path,
                List.of("sviazhsk-28-days", "c1-toolcall"));
        require(demo.size() == 2, "demo: " + demo.size());
        require("sviazhsk-28-days".equals(demo.get(0).id()), "demo порядок 0");
        require("c1-toolcall".equals(demo.get(1).id()), "demo порядок 1");
        require("book".equals(demo.get(0).category()),
                "категория sviazhsk: " + demo.get(0).category());
        require("code".equals(demo.get(1).category()),
                "категория c1: " + demo.get(1).category());
        expectError(() -> loader.load(path, List.of("unknown")), "не найден");
    }

    private static void withoutTraps(Path root) throws Exception {
        Path file = write(root, "three.json", 3);
        List<Day29Question> questions = new Day29QuestionLoader().load(file);
        require(questions.size() == 3, "3 вопроса: " + questions.size());
        require("q1".equals(questions.get(0).id()), "id q1");
    }

    private static void duplicateId(Path root) throws Exception {
        Path file = write(root, "dup.json", 3, node -> {
            ArrayNode questions = (ArrayNode) node.get("questions");
            ((ObjectNode) questions.get(1)).put("id", "q1");
        });
        expectError(() -> new Day29QuestionLoader().load(file), "повторяющийся");
    }

    private static void emptyFacts(Path root) throws Exception {
        Path file = write(root, "facts.json", 3, node -> {
            ArrayNode questions = (ArrayNode) node.get("questions");
            ((ObjectNode) questions.get(0)).putArray("facts");
        });
        expectError(() -> new Day29QuestionLoader().load(file), "facts");
    }

    private static void missingFile(Path path) {
        expectError(() -> new Day29QuestionLoader().load(path), "не найден");
    }

    private static Path write(Path root, String name, int count) throws Exception {
        return write(root, name, count, node -> {
        });
    }

    private static Path write(Path root, String name, int count,
                              java.util.function.Consumer<ObjectNode> mutate)
            throws Exception {
        ObjectNode node = JSON.createObjectNode();
        node.put("version", 1);
        ArrayNode questions = node.putArray("questions");
        for (int index = 1; index <= count; index++) {
            ObjectNode item = questions.addObject();
            item.put("id", "q" + index);
            item.put("question", "Вопрос " + index + "?");
            item.put("source", "data/documents/book.md");
            item.put("anchor", "якорь-" + index);
            ArrayNode facts = item.putArray("facts");
            facts.addArray().add("факт-" + index);
        }
        mutate.accept(node);
        Path file = root.resolve(name);
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(node), StandardCharsets.UTF_8);
        return file;
    }

    private static void expectError(Runnable action, String contains) {
        try {
            action.run();
            throw new AssertionError("ожидалась ошибка: " + contains);
        } catch (Day29BenchException e) {
            require(e.getMessage().contains(contains),
                    "текст ошибки: " + e.getMessage());
        }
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
