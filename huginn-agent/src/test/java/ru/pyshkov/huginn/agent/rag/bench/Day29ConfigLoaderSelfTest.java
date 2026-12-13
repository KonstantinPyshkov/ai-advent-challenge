package ru.pyshkov.huginn.agent.rag.bench;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.rag.RagPromptBuilder;
import ru.pyshkov.huginn.agent.rag.RagText;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Самотест загрузчика конфигурации Дня 29. */
public final class Day29ConfigLoaderSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REFUSAL = RagPromptBuilder.CITATIONS_REFUSAL;

    private static final String SCHEMA = "{\"answer\":\"...\",\"refused\":false,"
            + "\"sources\":[{\"n\":1,\"source\":\"...\",\"section\":\"...\","
            + "\"chunkId\":\"...\"}],\"citations\":[{\"n\":1,\"quote\":\"...\"}]}";

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day29-config");
        try {
            Path questions = writeQuestions(root);
            happyPath(root, questions);
            refusalWithoutPlaceholder(root, questions);
            brokenJson(root);
            missingFile(root.resolve("absent.json"));
            duplicateVariant(root, questions);
            unknownTemplate(root, questions);
            wrongVariantCount(root, questions);
            demoUnknownQuestion(root, questions);
            nonPositiveContext(root, questions);
            realConfig();
        } finally {
            deleteRecursively(root);
        }
        System.out.println("Day29ConfigLoaderSelfTest OK");
    }

    private static void happyPath(Path root, Path questions) throws Exception {
        Day29Config config = load(root, questions, null);
        require(config.configured(), "конфиг не прочитан: " + config.problem());
        require(config.usable(), "конфиг не usable");
        require(config.variants().size() == 7, "вариантов: " + config.variants().size());
        require(config.questionCount() == 10, "questionCount: " + config.questionCount());
        require("v1".equals(config.variants().get(0).id()), "первый вариант не v1");
        require("v7".equals(config.variants().get(6).id()), "последний вариант не v7");
        require(config.templates().size() == 3, "шаблонов: " + config.templates().size());
        for (String id : List.of("t1", "t2", "t3")) {
            Day29Template template = config.template(id);
            require(template != null, "нет шаблона " + id);
            require(RagText.contains(template.instructions(), REFUSAL),
                    "в шаблоне " + id + " нет фразы отказа");
            require(template.instructions().contains("\"sources\""),
                    "в шаблоне " + id + " нет sources");
            require(template.instructions().contains("chunkId"),
                    "в шаблоне " + id + " нет chunkId");
        }
        Day29Config.Scenario full = config.scenario("full");
        require(full != null && full.allQuestions(), "full не все вопросы");
        require("data/day29/bench-full.json".equals(full.resultsPath()),
                "full.resultsPath: " + full.resultsPath());
        require("config/day29/selected.json".equals(full.selectedPath()),
                "full.selectedPath: " + full.selectedPath());
        Day29Config.Scenario demo = config.scenario("demo");
        require(demo != null && demo.questionIds().equals(List.of("q1", "q2")),
                "demo ids: " + (demo == null ? "null" : demo.questionIds()));
        require(demo.selectedPath() == null, "demo.selectedPath должен быть null");
        require(config.variant("v4").numCtx() == 2048,
                "v4.numCtx: " + config.variant("v4").numCtx());
        require("t2".equals(config.variant("v6").template()), "v6.template");
    }

    private static void refusalWithoutPlaceholder(Path root, Path questions) throws Exception {
        Day29Config config = load(root, questions, "без плейсхолдера: " + SCHEMA);
        require(config.configured(), "fallback refusal: " + config.problem());
        require(RagText.contains(config.template("t2").instructions(), REFUSAL),
                "фраза отказа не дописана без плейсхолдера");
    }

    private static void brokenJson(Path root) throws Exception {
        Path broken = root.resolve("broken.json");
        Files.writeString(broken, "{ not json", StandardCharsets.UTF_8);
        Day29Config config = new Day29ConfigLoader().load(broken);
        require(!config.configured(), "битый JSON должен выключать режим");
        require(!config.usable(), "битый JSON не должен быть usable");
        require(config.problem().toLowerCase().contains("json"),
                "причина битого JSON: " + config.problem());
    }

    private static void missingFile(Path path) {
        Day29Config config = new Day29ConfigLoader().load(path);
        require(!config.configured(), "отсутствующий файл должен выключать режим");
        require(config.problem().contains("не найден"),
                "причина отсутствия: " + config.problem());
    }

    private static void duplicateVariant(Path root, Path questions) throws Exception {
        Day29Config config = load(root, questions, null, rootNode -> {
            ArrayNode variants = (ArrayNode) rootNode.get("variants");
            ((ObjectNode) variants.get(1)).put("id", "v1");
        });
        require(!config.configured(), "дубликат id должен выключать режим");
        require(config.problem().contains("повторяющийся"),
                "причина дубликата: " + config.problem());
    }

    private static void unknownTemplate(Path root, Path questions) throws Exception {
        Day29Config config = load(root, questions, null, rootNode -> {
            ArrayNode variants = (ArrayNode) rootNode.get("variants");
            ((ObjectNode) variants.get(0)).put("template", "t9");
        });
        require(!config.configured(), "неизвестный шаблон должен выключать режим");
        require(config.problem().contains("неизвестный шаблон"),
                "причина шаблона: " + config.problem());
    }

    private static void wrongVariantCount(Path root, Path questions) throws Exception {
        Day29Config config = load(root, questions, null, rootNode -> {
            ArrayNode variants = (ArrayNode) rootNode.get("variants");
            variants.remove(6);
        });
        require(!config.configured(), "6 вариантов должны выключать режим");
        require(config.problem().contains("7"),
                "причина числа вариантов: " + config.problem());
    }

    private static void demoUnknownQuestion(Path root, Path questions) throws Exception {
        Day29Config config = load(root, questions, null, rootNode -> {
            ObjectNode demo = (ObjectNode) rootNode.get("scenarios").get("demo");
            ArrayNode ids = demo.putArray("questionIds");
            ids.add("unknown-question");
        });
        require(!config.configured(), "неизвестный demo id должен выключать режим");
        require(config.problem().contains("неизвестный вопрос"),
                "причина demo id: " + config.problem());
    }

    private static void nonPositiveContext(Path root, Path questions) throws Exception {
        Day29Config config = load(root, questions, null, rootNode -> {
            ArrayNode variants = (ArrayNode) rootNode.get("variants");
            ((ObjectNode) variants.get(0)).put("numCtx", 0);
        });
        require(!config.configured(), "numCtx=0 должен выключать режим");
        require(config.problem().contains("положительным"),
                "причина numCtx: " + config.problem());
    }

    private static void realConfig() {
        Path path = Path.of("config/day29/rag-bench.json");
        require(Files.isRegularFile(path), "config/day29/rag-bench.json не создан");
        Day29Config config = new Day29ConfigLoader().load(path);
        require(config.usable(), "реальный rag-bench.json: " + config.problem());
        require(config.variants().size() == 7, "реальных вариантов: "
                + config.variants().size());
        require(config.topK() == 5, "topK: " + config.topK());
        require(config.maxOutputTokens() == 400, "maxOutputTokens: "
                + config.maxOutputTokens());
        require("10m".equals(config.keepAlive()), "keepAlive: " + config.keepAlive());
        require(config.memoryBudgetBytes() == 12884901888L,
                "memoryBudgetBytes: " + config.memoryBudgetBytes());
        require(config.questionCount() == 10, "вопросов: " + config.questionCount());
        require(config.scenario("demo").questionIds().equals(
                        List.of("sviazhsk-28-days", "c1-toolcall")),
                "demo ids: " + config.scenario("demo").questionIds());
        require("qwen3.5:9b-mxfp8".equals(config.variant("v2").model()),
                "v2.model: " + config.variant("v2").model());
        require("mxfp8".equals(config.variant("v2").quantization()),
                "v2.quantization");
        require(config.variant("v3").numCtx() == 8192
                        && "qwen3.5:2b-mlx".equals(config.variant("v3").model()),
                "v3 не 2b/8192");
        require(config.variant("v4").numCtx() == 2048, "v4.numCtx");
        require(config.variant("v5").numCtx() == 1024, "v5.numCtx");
        for (String id : List.of("t1", "t2", "t3")) {
            Day29Template template = config.template(id);
            require(template != null && !template.name().isBlank(), "template " + id);
            require(RagText.contains(template.instructions(), REFUSAL),
                    "в реальном шаблоне " + id + " нет фразы отказа");
            require(template.instructions().contains("\"citations\""),
                    "в реальном шаблоне " + id + " нет citations");
            require(template.instructions().contains("\"chunkId\""),
                    "в реальном шаблоне " + id + " нет chunkId");
        }
        Path eval = Path.of("config/day29/rag-eval.json");
        Path legacy = Path.of("config/day28/rag-eval.json");
        require(Files.isRegularFile(eval), "config/day29/rag-eval.json не создан");
        try {
            require(Files.readString(eval, StandardCharsets.UTF_8)
                            .equals(Files.readString(legacy, StandardCharsets.UTF_8)),
                    "config/day29/rag-eval.json не совпадает с Днём 28");
        } catch (Exception e) {
            throw new AssertionError("не удалось сравнить rag-eval: " + e.getMessage(), e);
        }
    }

    private static Day29Config load(Path root, Path questions, String t2Instructions)
            throws Exception {
        return load(root, questions, t2Instructions, node -> {
        });
    }

    private static Day29Config load(Path root, Path questions, String t2Instructions,
                                    java.util.function.Consumer<ObjectNode> mutate)
            throws Exception {
        ObjectNode node = configNode(questions);
        if (t2Instructions != null) {
            ObjectNode t2 = (ObjectNode) node.get("templates").get("t2");
            t2.put("instructions", t2Instructions);
        }
        mutate.accept(node);
        Path file = root.resolve("bench-" + System.nanoTime() + ".json");
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(node), StandardCharsets.UTF_8);
        return new Day29ConfigLoader().load(file);
    }

    private static ObjectNode configNode(Path questions) {
        ObjectNode root = JSON.createObjectNode();
        root.put("version", 1);
        root.put("enabled", true);
        root.put("questionsPath", questions.toString());
        root.put("defaultScenario", "full");
        root.put("topK", 5);
        root.put("maxOutputTokens", 400);
        root.put("keepAlive", "10m");
        root.put("memoryBudgetBytes", 12884901888L);

        ObjectNode scenarios = root.putObject("scenarios");
        ObjectNode full = scenarios.putObject("full");
        full.putNull("questionIds");
        full.put("resultsPath", "data/day29/bench-full.json");
        full.put("selectedPath", "config/day29/selected.json");
        ObjectNode demo = scenarios.putObject("demo");
        demo.putArray("questionIds").add("q1").add("q2");
        demo.put("resultsPath", "data/day29/bench-demo.json");

        ObjectNode templates = root.putObject("templates");
        templates.putObject("t1").put("name", "T1")
                .put("instructions", "Строгий JSON: " + SCHEMA
                        + "\nЕсли ответа нет: \"" + REFUSAL + "\"");
        templates.putObject("t2").put("name", "T2")
                .put("instructions", "Few-shot JSON: " + SCHEMA
                        + "\nЕсли ответа нет: \"{{refusal}}\"");
        templates.putObject("t3").put("name", "T3")
                .put("instructions", "Кратко: " + SCHEMA
                        + "\nЕсли ответа нет: \"{{refusal}}\"");

        ArrayNode variants = root.putArray("variants");
        for (int index = 1; index <= 7; index++) {
            ObjectNode variant = variants.addObject();
            variant.put("id", "v" + index);
            variant.put("label", "Вариант " + index);
            variant.put("model", "model-" + index);
            variant.put("quantization", index % 2 == 0 ? "mxfp8" : "nvfp4");
            variant.put("numCtx", index == 4 ? 2048 : index == 5 ? 1024 : 8192);
            variant.put("template", index == 6 ? "t2" : index == 7 ? "t3" : "t1");
        }
        return root;
    }

    private static Path writeQuestions(Path root) throws Exception {
        ObjectNode rootNode = JSON.createObjectNode();
        rootNode.put("version", 1);
        ArrayNode questions = rootNode.putArray("questions");
        for (int index = 1; index <= 10; index++) {
            ObjectNode item = questions.addObject();
            item.put("id", "q" + index);
            item.put("question", "Вопрос " + index + "?");
            item.put("source", "data/documents/book.md");
            item.put("anchor", "якорь-" + index);
            item.put("expected", "ответ-" + index);
            ArrayNode facts = item.putArray("facts");
            facts.addArray().add("факт-" + index);
        }
        Path file = root.resolve("questions.json");
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(rootNode), StandardCharsets.UTF_8);
        return file;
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
