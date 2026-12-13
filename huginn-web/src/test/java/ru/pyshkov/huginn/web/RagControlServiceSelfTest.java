package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.EmbeddingPort;
import ru.pyshkov.huginn.agent.index.IndexedChunk;
import ru.pyshkov.huginn.agent.rag.RagService;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;
import ru.pyshkov.huginn.agent.rag.VectorIndexPort;
import ru.pyshkov.huginn.agent.rag.VectorPoint;
import ru.pyshkov.huginn.agent.rag.control.RagControlConfig;
import ru.pyshkov.huginn.agent.rag.control.RagControlConfigLoader;
import ru.pyshkov.huginn.agent.rag.control.RagControlException;
import ru.pyshkov.huginn.agent.rag.control.RagControlReport;
import ru.pyshkov.huginn.agent.rag.control.RagControlReportStore;
import ru.pyshkov.huginn.agent.rag.control.RagControlResult;
import ru.pyshkov.huginn.agent.rag.control.RagControlRetriever;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Usage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** Самотест сервиса контрольного прогона на фейковых зависимостях. */
public final class RagControlServiceSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SOURCE = "src.md";
    private static final String SECTION = "sec";

    public static void main(String[] args) throws Exception {
        realConfigs();
        Path root = Files.createTempDirectory("day28-control-service");
        try {
            runScenario(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("RagControlServiceSelfTest OK");
    }

    private static void realConfigs() {
        Path ragFile = Path.of("config/day28/rag.json");
        if (Files.isRegularFile(ragFile)) {
            RagConfig config = new RagConfigLoader().load(ragFile);
            require(config.usable(), "day28 rag.json: " + config.problem());
            require("data/day21-index.db".equals(config.indexDb()),
                    "day28 rag.json indexDb: " + config.indexDb());
            require("config/day28/rag-eval.json".equals(config.evalQuestions()),
                    "day28 rag.json evalQuestions: " + config.evalQuestions());
            require("data/day28/legacy-eval.json".equals(config.evalResults()),
                    "day28 rag.json evalResults: " + config.evalResults());
        }
        Path controlFile = Path.of("config/day28/rag-control.json");
        if (Files.isRegularFile(controlFile)) {
            RagControlConfig config = new RagControlConfigLoader().load(controlFile);
            require(config.usable(), "day28 rag-control.json: " + config.problem());
            require("config/day28/rag-eval.json".equals(config.questionsPath()),
                    "day28 rag-control questionsPath: " + config.questionsPath());
            require("config/day28/rag-traps.json".equals(config.trapsPath()),
                    "day28 rag-control trapsPath: " + config.trapsPath());
            require("data/day28/control-local.json".equals(config.resultsLocal()),
                    "day28 rag-control resultsLocal: " + config.resultsLocal());
            require("data/day28/control-cloud.json".equals(config.resultsCloud()),
                    "day28 rag-control resultsCloud: " + config.resultsCloud());
        }
        require(Files.isRegularFile(Path.of("config/day28/rag-eval.json")),
                "config/day28/rag-eval.json не создан");
        require(Files.isRegularFile(Path.of("config/day28/rag-traps.json")),
                "config/day28/rag-traps.json не создан");
    }

    private static void runScenario(Path root) throws Exception {
        Path questions = root.resolve("rag-eval.json");
        Path traps = root.resolve("rag-traps.json");
        writeQuestions(questions);
        writeTraps(traps);

        FakeStore store = new FakeStore(chunks());
        FakeVectorIndex vectorIndex = new FakeVectorIndex();
        RagService ragService = new RagService(new FakeEmbeddings(), vectorIndex,
                "huginn_structural", 5);
        RagConfig ragConfig = ragConfig(root, questions);
        RagRuntime runtime = new RagRuntime(ragConfig, ragService, null, null, null,
                store, vectorIndex);
        RagControlConfig control = new RagControlConfig(true, questions.toString(),
                traps.toString(), root.resolve("out/control-local.json").toString(),
                root.resolve("out/control-cloud.json").toString(), 5, 2, 2, 600,
                "strict-json-v1", null);
        FakeModel model = new FakeModel();
        RagControlService service = new TestService(control, model, runtime, 8192,
                new FakeRetriever(), new RagControlReportStore());

        RagControlService.Status status = service.status();
        require(status.enabled(), "status.enabled");
        require(status.reason() == null, "status.reason " + status.reason());
        require("local".equals(status.role()), "status.role " + status.role());
        require(status.structuralChunks() == 10,
                "status.structuralChunks " + status.structuralChunks());
        require(status.fixedChunks() == 0, "status.fixedChunks " + status.fixedChunks());
        require(status.contextLimit() == 8192, "status.contextLimit");
        require(!status.active(), "status.active до start");

        RagControlService.StartResponse start = service.start();
        require(start.knowledge().size() == 10, "start.knowledge");
        require(start.traps().size() == 5, "start.traps");
        require("local".equals(start.role()), "start.role");
        require(start.topK() == 5 && start.reducedTopK() == 2, "start.topK");
        require(service.status().active(), "status.active после start");

        expectConflict(() -> service.ask(start.runId(), "q1", "reduced"));
        expectConflict(() -> service.ask("чужой-run", "q1", "full"));
        expectBadRequest(() -> service.ask(start.runId(), "unknown", "full"));

        model.wrongQuestions.add(5);
        for (int index = 1; index <= 10; index++) {
            RagControlResult result = service.ask(start.runId(), "q" + index, "full");
            require("full".equals(result.phase()), "full.phase " + result.phase());
            require(result.correct() == (index != 5),
                    "full q" + index + " correct: " + result.correct());
        }
        expectConflict(() -> service.ask(start.runId(), "q1", "full"));

        for (int index = 1; index <= 5; index++) {
            RagControlResult result = service.ask(start.runId(), "t" + index, "trap");
            require(result.correct(), "trap t" + index + " correct");
            require(result.refused(), "trap t" + index + " refused");
        }
        expectConflict(() -> service.ask(start.runId(), "t1", "trap"));
        expectConflict(() -> service.ask(start.runId(), "q5", "reduced"));

        model.wrongQuestions.add(1);
        RagControlResult lost = service.ask(start.runId(), "q1", "reduced");
        require(!lost.correct(), "reduced q1 должен быть неверным");
        model.wrongQuestions.remove(1);
        for (int index = 2; index <= 10; index++) {
            if (index == 5) {
                continue;
            }
            RagControlResult result = service.ask(start.runId(), "q" + index, "reduced");
            require(result.correct(), "reduced q" + index + " correct");
        }
        expectConflict(() -> service.ask(start.runId(), "q1", "reduced"));

        RagControlService.FinishResponse finish = service.finish(start.runId());
        require(finish.counts().get("knowledge") == 10,
                "finish.knowledge " + finish.counts());
        require(finish.counts().get("traps") == 5, "finish.traps " + finish.counts());
        require(finish.counts().get("reduced") == 9, "finish.reduced " + finish.counts());
        require(finish.path().endsWith("control-local.json"), "finish.path " + finish.path());
        require(Files.isRegularFile(Path.of(finish.path())), "отчёт не создан");
        RagControlReport report = new RagControlReportStore().load(Path.of(finish.path()));
        require(report.knowledge().size() == 10, "report.knowledge");
        require(report.traps().size() == 5, "report.traps");
        require(report.contextLoss().tested() == 9,
                "report.contextLoss.tested " + report.contextLoss().tested());
        require(report.contextLoss().lost() == 1,
                "report.contextLoss.lost " + report.contextLoss().lost());
        require(report.contextLoss().lostIds().equals(List.of("q1")),
                "report.contextLoss.lostIds " + report.contextLoss().lostIds());
        require(report.summary().knowledgeCorrect() == 9,
                "report.knowledgeCorrect " + report.summary().knowledgeCorrect());
        require(report.summary().trapsRefused() == 5,
                "report.trapsRefused " + report.summary().trapsRefused());
        require(report.summary().reducedTotal() == 9,
                "report.reducedTotal " + report.summary().reducedTotal());
        require(report.summary().reducedCorrect() == 8,
                "report.reducedCorrect " + report.summary().reducedCorrect());
        require(!service.status().active(), "status.active после finish");
        expectConflict(() -> service.finish(start.runId()));

        RagControlService.StartResponse second = service.start();
        service.ask(second.runId(), "q1", "full");
        RagControlException incomplete = expectConflict(() -> service.finish(second.runId()));
        require(incomplete.getMessage().contains("full:q2"),
                "неполный finish: " + incomplete.getMessage());
        require(incomplete.getMessage().contains("trap:t1"),
                "неполный finish без ловушек: " + incomplete.getMessage());
    }

    private static void writeQuestions(Path file) throws Exception {
        ObjectNode root = JSON.createObjectNode();
        root.put("version", 1);
        root.put("topK", 5);
        ArrayNode array = root.putArray("questions");
        for (int index = 1; index <= 10; index++) {
            ObjectNode item = array.addObject();
            item.put("id", "q" + index);
            item.put("question", "Вопрос " + index + "?");
            item.put("source", SOURCE);
            item.put("anchor", "anchor-" + index);
            item.put("expected", "Ожидание " + index);
            ArrayNode facts = item.putArray("facts");
            facts.addArray().add("факт-" + index);
        }
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(root), StandardCharsets.UTF_8);
    }

    private static void writeTraps(Path file) throws Exception {
        ObjectNode root = JSON.createObjectNode();
        root.put("version", 1);
        ArrayNode array = root.putArray("questions");
        for (int index = 1; index <= 5; index++) {
            ObjectNode item = array.addObject();
            item.put("id", "t" + index);
            item.put("question", "Ловушка " + index + "?");
            item.put("topic", "Тема " + index);
            item.put("whyAbsent", "Ответа нет " + index);
        }
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(root), StandardCharsets.UTF_8);
    }

    private static RagConfig ragConfig(Path root, Path questions) throws Exception {
        ObjectNode rootNode = JSON.createObjectNode();
        rootNode.put("version", 1);
        rootNode.put("enabled", true);
        rootNode.put("qdrantUrl", "http://127.0.0.1:6333");
        rootNode.put("ollamaUrl", "http://127.0.0.1:11434");
        rootNode.put("embeddingModel", "bge-m3");
        rootNode.put("strategy", "structural");
        rootNode.put("collection", "huginn_structural");
        rootNode.put("fixedCollection", "huginn_fixed");
        rootNode.put("topK", 5);
        rootNode.put("retrieveTopK", 20);
        rootNode.put("scoreThreshold", 0.5);
        rootNode.put("rrfK", 60);
        rootNode.put("vectorWeight", 1.0);
        rootNode.put("lexicalWeight", 0.9);
        rootNode.put("rewriteTimeoutSeconds", 10);
        rootNode.put("rewriteMaxTokens", 60);
        rootNode.put("indexDb", root.resolve("index.db").toString());
        rootNode.put("evalQuestions", questions.toString());
        rootNode.put("evalResults", root.resolve("legacy.json").toString());
        Path file = root.resolve("rag.json");
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(rootNode), StandardCharsets.UTF_8);
        RagConfig config = new RagConfigLoader().load(file);
        require(config.usable(), "ragConfig: " + config.problem());
        return config;
    }

    private static List<IndexedChunk> chunks() {
        List<IndexedChunk> chunks = new ArrayList<>();
        for (int index = 1; index <= 10; index++) {
            String text = "anchor-" + index + " факт-" + index;
            chunks.add(new IndexedChunk("structural", SOURCE, "src", SECTION,
                    "c" + index, index, text, text.length()));
        }
        return chunks;
    }

    private static ScoredChunk chunk(int index) {
        String text = "anchor-" + index + " факт-" + index;
        return new ScoredChunk("c" + index, "structural", SOURCE, "src", SECTION,
                text, 0.9);
    }

    private static RagControlException expectConflict(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидался конфликт");
        } catch (RagControlException e) {
            require(e.conflict(), "ожидался conflict, получено: " + e.getMessage());
            return e;
        }
    }

    private static void expectBadRequest(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидалась ошибка запроса");
        } catch (RagControlException e) {
            require(!e.conflict(), "ожидался 400, получен conflict");
        }
    }

    private static int questionNumber(String user) {
        StringBuilder digits = new StringBuilder();
        for (int index = 0; index < user.length(); index++) {
            char symbol = user.charAt(index);
            if (Character.isDigit(symbol)) {
                digits.append(symbol);
            }
        }
        return digits.isEmpty() ? 1 : Integer.parseInt(digits.toString());
    }

    private static String answer(int number, boolean withFact) {
        ObjectNode root = JSON.createObjectNode();
        root.put("answer", withFact ? "Ответ: факт-" + number + "." : "Ответ без факта.");
        root.put("refused", false);
        ObjectNode source = root.putArray("sources").addObject();
        source.put("n", 1);
        source.put("source", SOURCE);
        source.put("section", SECTION);
        source.put("chunkId", "c" + number);
        ObjectNode citation = root.putArray("citations").addObject();
        citation.put("n", 1);
        citation.put("quote", "факт-" + number);
        return root.toString();
    }

    private static String refusal() {
        ObjectNode root = JSON.createObjectNode();
        root.put("answer", "Не знаю. Уточните вопрос: в найденных фрагментах "
                + "нет прямого ответа.");
        root.put("refused", true);
        root.putArray("sources");
        root.putArray("citations");
        return root.toString();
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

    private static final class TestService extends RagControlService {

        private TestService(RagControlConfig config, ModelPort model, RagRuntime runtime,
                            int numCtx, RagControlRetriever retriever,
                            RagControlReportStore store) {
            super(config, model, runtime, numCtx, retriever, store);
        }

        @Override
        protected String availabilityProblem() {
            return null;
        }
    }

    private static final class FakeRetriever implements RagControlRetriever {

        private String question = "";

        @Override
        public float[] embed(String question) {
            this.question = question;
            return new float[]{0.1f, 0.2f};
        }

        @Override
        public List<ScoredChunk> search(float[] vector, String collection, int limit) {
            int number = questionNumber(question);
            List<ScoredChunk> results = new ArrayList<>();
            results.add(chunk(number));
            for (int index = 1; index <= 5; index++) {
                if (index != number) {
                    results.add(chunk(index));
                }
            }
            return results.subList(0, Math.min(limit, results.size()));
        }
    }

    private static final class FakeModel implements ModelPort {

        private final Set<Integer> wrongQuestions = new HashSet<>();

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake-model", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return chat(command, event -> {
            });
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            AgentMessage user = command.messages().get(1);
            String text = user.content();
            boolean trap = text.startsWith("Ловушка");
            int number = questionNumber(text);
            String reply = trap ? refusal()
                    : answer(number, !wrongQuestions.contains(number));
            events.accept(new AgentEvent.ModelDelta(reply));
            ModelMetrics metrics = new ModelMetrics(0, 0, 0, 0, 5, 100, 20,
                    8192, "fake-model", null, 0);
            Usage usage = new Usage(100, 20, null, 15L, metrics);
            events.accept(new AgentEvent.UsageUpdated(usage));
            return new ChatResult(reply, List.of(), "stop", usage, metrics);
        }
    }

    private static final class FakeEmbeddings implements EmbeddingPort {

        @Override
        public String model() {
            return "fake-embed";
        }

        @Override
        public int dimension() {
            return 2;
        }

        @Override
        public List<float[]> embed(List<String> texts) {
            List<float[]> vectors = new ArrayList<>();
            for (int index = 0; index < texts.size(); index++) {
                vectors.add(new float[]{0.1f, 0.2f});
            }
            return vectors;
        }
    }

    private static final class FakeVectorIndex implements VectorIndexPort {

        @Override
        public void ensureCollection(String collection, int dim) {
        }

        @Override
        public void recreateCollection(String collection, int dim) {
        }

        @Override
        public void upsert(String collection, List<VectorPoint> points) {
        }

        @Override
        public List<ScoredChunk> search(String collection, float[] vector, int topK) {
            return List.of();
        }

        @Override
        public int pointsCount(String collection) {
            return 0;
        }

        @Override
        public boolean healthy() {
            return false;
        }
    }

    private static final class FakeStore implements DocumentIndexStore {

        private final List<IndexedChunk> chunks;

        private FakeStore(List<IndexedChunk> chunks) {
            this.chunks = chunks;
        }

        @Override
        public void replaceStrategy(String strategy, List<IndexedChunk> strategyChunks,
                                    List<float[]> vectors, String model, int dim) {
            throw new UnsupportedOperationException("тест не пишет в индекс");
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
            if (!"structural".equals(strategy)) {
                return null;
            }
            return new StrategyMeta("fake-embed", 2, chunks.size(), 0,
                    "2026-12-13T18:00:00Z");
        }

        @Override
        public boolean hasStrategy(String strategy) {
            return "structural".equals(strategy);
        }
    }
}
