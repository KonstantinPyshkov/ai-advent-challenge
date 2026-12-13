package ru.pyshkov.huginn.agent.rag.control;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.IndexedChunk;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Самотест загрузчика и разрешения вопросов контрольного прогона. */
public final class RagControlQuestionLoaderSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BOOK = "data/documents/History_of_Russia_7th_grade.md";
    private static final String CONFIG = "data/documents/config-README.md";
    private static final String CODE = "data/documents/AgentEvent.java";

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day28-control-questions");
        try {
            valid(root);
            chunkIdWithoutAnchor(root);
            missingAnchor(root);
            missingFacts(root);
            wrongCounts(root);
            duplicateId(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("RagControlQuestionLoaderSelfTest OK");
    }

    private static void valid(Path root) throws Exception {
        Path questions = root.resolve("rag-eval.json");
        Path traps = root.resolve("rag-traps.json");
        writeQuestions(questions, defaultSpecs());
        writeTraps(traps, defaultTraps());

        RagControlQuestions loaded = loader().load(questions, traps);
        require(loaded.questions().size() == 10,
                "questions: " + loaded.questions().size());
        require(loaded.traps().size() == 5, "traps: " + loaded.traps().size());

        RagControlQuestion first = loaded.questions().get(0);
        require("q1".equals(first.id()), "q1.id " + first.id());
        require("b1".equals(first.resolvedChunkId()), "q1.resolved " + first.resolvedChunkId());
        require("book".equals(first.category()), "q1.category " + first.category());

        RagControlQuestion chunkId = loaded.questions().get(5);
        require("structural-config-README-00011".equals(chunkId.resolvedChunkId()),
                "q6.resolved " + chunkId.resolvedChunkId());
        require("config".equals(chunkId.category()), "q6.category " + chunkId.category());
        RagControlQuestion fallback = loaded.questions().get(6);
        require("config-2".equals(fallback.resolvedChunkId()),
                "q7 fallback: " + fallback.resolvedChunkId());
        RagControlQuestion code = loaded.questions().get(8);
        require("code-1".equals(code.resolvedChunkId()), "q9.resolved " + code.resolvedChunkId());
        require("code".equals(code.category()), "q9.category " + code.category());

        require("t1".equals(loaded.traps().get(0).id()), "trap.id");
        require(loaded.traps().get(0).whyAbsent().contains("Причина 1"),
                "trap.whyAbsent " + loaded.traps().get(0).whyAbsent());
    }

    private static void chunkIdWithoutAnchor(Path root) throws Exception {
        Path questions = root.resolve("stale-chunk-id.json");
        Path traps = root.resolve("stale-chunk-id-traps.json");
        List<QuestionSpec> specs = new ArrayList<>(defaultSpecs());
        // b2 существует и совпадает по source, но якоря q1 в нём нет: старый
        // chunkId должен быть отброшен и найден anchor в b1.
        specs.set(0, new QuestionSpec("q1", BOOK, "anchor-book-1",
                List.of(List.of("fact-book-1-a")), "b2"));
        writeQuestions(questions, specs);
        writeTraps(traps, defaultTraps());
        RagControlQuestions loaded = loader().load(questions, traps);
        RagControlQuestion first = loaded.questions().get(0);
        require("b1".equals(first.resolvedChunkId()),
                "chunkId без anchor не откатился на anchor: " + first.resolvedChunkId());
    }

    private static void missingAnchor(Path root) throws Exception {
        Path questions = root.resolve("no-anchor.json");
        Path traps = root.resolve("no-anchor-traps.json");
        List<QuestionSpec> specs = new ArrayList<>(defaultSpecs());
        specs.set(0, new QuestionSpec("q1", BOOK, "якоря нет в индексе",
                List.of(List.of("fact-book-1-a")), null));
        writeQuestions(questions, specs);
        writeTraps(traps, defaultTraps());
        RagControlException error = expect(() -> loader().load(questions, traps));
        require(error.getMessage().contains("q1"), "missing anchor id: " + error.getMessage());
        require(error.getMessage().contains("якоря нет в индексе"),
                "missing anchor text: " + error.getMessage());
    }

    private static void missingFacts(Path root) throws Exception {
        Path questions = root.resolve("no-facts.json");
        Path traps = root.resolve("no-facts-traps.json");
        List<QuestionSpec> specs = new ArrayList<>(defaultSpecs());
        specs.set(0, new QuestionSpec("q1", BOOK, "anchor-book-1",
                List.of(List.of("факта нет в индексе")), null));
        writeQuestions(questions, specs);
        writeTraps(traps, defaultTraps());
        RagControlException error = expect(() -> loader().load(questions, traps));
        require(error.getMessage().contains("q1"), "missing fact id: " + error.getMessage());
        require(error.getMessage().contains("группа фактов"),
                "missing fact text: " + error.getMessage());
    }

    private static void wrongCounts(Path root) throws Exception {
        Path questions = root.resolve("nine.json");
        Path traps = root.resolve("four-traps.json");
        writeQuestions(questions, defaultSpecs().subList(0, 9));
        writeTraps(traps, defaultTraps().subList(0, 4));
        RagControlException error = expect(() -> loader().load(questions, traps));
        require(error.getMessage().contains("ровно 10"),
                "wrong questions count: " + error.getMessage());

        writeQuestions(questions, defaultSpecs());
        RagControlException trapsError = expect(() -> loader().load(questions, traps));
        require(trapsError.getMessage().contains("ровно 5"),
                "wrong traps count: " + trapsError.getMessage());
    }

    private static void duplicateId(Path root) throws Exception {
        Path questions = root.resolve("duplicate.json");
        Path traps = root.resolve("duplicate-traps.json");
        List<QuestionSpec> specs = new ArrayList<>(defaultSpecs());
        specs.set(1, new QuestionSpec("q1", BOOK, "anchor-book-2",
                List.of(List.of("fact-book-2-a")), null));
        writeQuestions(questions, specs);
        writeTraps(traps, defaultTraps());
        RagControlException error = expect(() -> loader().load(questions, traps));
        require(error.getMessage().contains("повторяющийся id"),
                "duplicate id: " + error.getMessage());
    }

    private static RagControlQuestionLoader loader() {
        return new RagControlQuestionLoader(new FakeStore(chunks()), "structural");
    }

    private static List<IndexedChunk> chunks() {
        return List.of(
                chunk("b1", BOOK, "Раздел 1", "anchor-book-1 fact-book-1-a "
                        + "anchor-book-2 fact-book-2-a anchor-book-3 fact-book-3-a "
                        + "anchor-book-4 fact-book-4-a anchor-book-5 fact-book-5-a"),
                chunk("b2", BOOK, "Раздел 1", "fact-book-1-b"),
                chunk("structural-config-README-00011", CONFIG, "MCP",
                        "anchor-config-6 fact-config-6-a"),
                chunk("config-2", CONFIG, "MCP", "anchor-config-7 fact-config-7-a "
                        + "anchor-config-8 fact-config-8-a"),
                chunk("code-1", CODE, "События", "anchor-code-9 fact-code-9-a "
                        + "anchor-code-10 fact-code-10-a"));
    }

    private static IndexedChunk chunk(String id, String source, String section, String text) {
        return new IndexedChunk("structural", source, "document", section, id, 0,
                text, text.length());
    }

    private static List<QuestionSpec> defaultSpecs() {
        return List.of(
                spec("q1", BOOK, "anchor-book-1", "fact-book-1-a", "fact-book-1-b"),
                spec("q2", BOOK, "anchor-book-2", "fact-book-2-a"),
                spec("q3", BOOK, "anchor-book-3", "fact-book-3-a"),
                spec("q4", BOOK, "anchor-book-4", "fact-book-4-a"),
                spec("q5", BOOK, "anchor-book-5", "fact-book-5-a"),
                new QuestionSpec("q6", CONFIG, "anchor-config-6",
                        List.of(List.of("fact-config-6-a")),
                        "structural-config-README-00011"),
                new QuestionSpec("q7", CONFIG, "anchor-config-7",
                        List.of(List.of("fact-config-7-a")), "чужого-чанка-нет"),
                spec("q8", CONFIG, "anchor-config-8", "fact-config-8-a"),
                spec("q9", CODE, "anchor-code-9", "fact-code-9-a"),
                spec("q10", CODE, "anchor-code-10", "fact-code-10-a"));
    }

    private static QuestionSpec spec(String id, String source, String anchor,
                                     String... facts) {
        List<List<String>> groups = new ArrayList<>();
        for (String fact : facts) {
            groups.add(List.of(fact));
        }
        return new QuestionSpec(id, source, anchor, groups, null);
    }

    private static List<TrapSpec> defaultTraps() {
        return List.of(
                new TrapSpec("t1", "Ловушка 1?", "Тема 1", "Причина 1"),
                new TrapSpec("t2", "Ловушка 2?", "Тема 2", "Причина 2"),
                new TrapSpec("t3", "Ловушка 3?", "Тема 3", "Причина 3"),
                new TrapSpec("t4", "Ловушка 4?", "Тема 4", "Причина 4"),
                new TrapSpec("t5", "Ловушка 5?", "Тема 5", "Причина 5"));
    }

    private static void writeQuestions(Path file, List<QuestionSpec> specs) throws Exception {
        ObjectNode root = JSON.createObjectNode();
        root.put("version", 1);
        root.put("topK", 5);
        ArrayNode array = root.putArray("questions");
        for (QuestionSpec spec : specs) {
            ObjectNode item = array.addObject();
            item.put("id", spec.id());
            item.put("question", "Вопрос " + spec.id() + "?");
            item.put("source", spec.source());
            item.put("anchor", spec.anchor());
            item.put("expected", "Ожидание " + spec.id());
            if (spec.chunkId() != null) {
                item.put("chunkId", spec.chunkId());
            }
            ArrayNode facts = item.putArray("facts");
            for (List<String> group : spec.facts()) {
                ArrayNode alternatives = facts.addArray();
                group.forEach(alternatives::add);
            }
        }
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(root), StandardCharsets.UTF_8);
    }

    private static void writeTraps(Path file, List<TrapSpec> specs) throws Exception {
        ObjectNode root = JSON.createObjectNode();
        root.put("version", 1);
        ArrayNode array = root.putArray("questions");
        for (TrapSpec spec : specs) {
            ObjectNode item = array.addObject();
            item.put("id", spec.id());
            item.put("question", spec.question());
            item.put("topic", spec.topic());
            item.put("whyAbsent", spec.whyAbsent());
        }
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(root), StandardCharsets.UTF_8);
    }

    private static RagControlException expect(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидалась RagControlException");
        } catch (RagControlException e) {
            return e;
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

    private record QuestionSpec(String id, String source, String anchor,
                                List<List<String>> facts, String chunkId) {
    }

    private record TrapSpec(String id, String question, String topic, String whyAbsent) {
    }

    private static final class FakeStore implements DocumentIndexStore {

        private final List<IndexedChunk> chunks;

        private FakeStore(List<IndexedChunk> chunks) {
            this.chunks = chunks;
        }

        @Override
        public void replaceStrategy(String strategy, List<IndexedChunk> strategyChunks,
                                    List<float[]> vectors, String model, int dim) {
            throw new UnsupportedOperationException("загрузчик не пишет в индекс");
        }

        @Override
        public List<IndexedChunk> readChunks(String strategy) {
            return chunks;
        }

        @Override
        public List<float[]> readVectors(String strategy) {
            return List.of();
        }

        @Override
        public StrategyMeta meta(String strategy) {
            return null;
        }

        @Override
        public boolean hasStrategy(String strategy) {
            return true;
        }
    }
}
