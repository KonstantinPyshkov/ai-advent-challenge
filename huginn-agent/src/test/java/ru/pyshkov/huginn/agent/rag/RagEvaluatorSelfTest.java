package ru.pyshkov.huginn.agent.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.IndexedChunk;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Сквозной самотест прогона RAG-проверки на фейковых модели, поиске и индексе:
 * попадания и промахи поиска, верность, классификация, сводка, JSON и загрузка.
 */
public final class RagEvaluatorSelfTest {

    private static final String SOURCE = "data/documents/book.md";
    private static final String STRUCTURAL = "structural";
    private static final String COLLECTION = "huginn_structural";
    private static final String FIXED = "huginn_fixed";

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day22-eval");
        try {
            ignoresBackticks();
            runsAndClassifies(root);
            loadErrors(root);
            validationBeforeLlm(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("RagEvaluatorSelfTest OK");
    }

    private static void ignoresBackticks() {
        String answer = "поле `call` типа `ToolCall`";
        String fact = "call типа ToolCall";
        require(RagText.normalize(answer).equals("поле call типа toolcall"),
                "normalize с backticks: " + RagText.normalize(answer));
        require(RagText.contains(answer, fact),
                "ответ с backticks не совпал с фактом без backticks");
        require(RagText.contains("поле call типа ToolCall", "`call` типа `ToolCall`"),
                "факт с backticks не совпал с ответом без backticks");
        require(RagText.contains("В 1147 году основана Москва.", "1147 год"),
                "якорь без backticks сломан");
        require(RagText.contains("Ёлка растёт.", "елка"),
                "нормализация ё/е сломана");
    }

    private static void runsAndClassifies(Path root) throws IOException {
        FakeModel model = modelWithAnswers();
        FakeRetriever retriever = retriever();
        FakeStore store = store();
        List<RagEvaluation.Progress> progress = new ArrayList<>();
        Path results = root.resolve("nested/day22-rag-eval.json");
        RagEvaluation evaluation = new RagEvaluation(model, retriever, store,
                STRUCTURAL, COLLECTION, FIXED, 5, results);

        RagEvaluation.Report report = evaluation.run(questions(), progress::add);

        require(report.questions().size() == 3, "строк отчёта: " + report.questions().size());
        require(retriever.embedCalls == 3, "эмбеддингов: " + retriever.embedCalls);
        require(retriever.collections.equals(List.of(
                        COLLECTION, FIXED,
                        COLLECTION, FIXED,
                        COLLECTION, FIXED)),
                "коллекции поиска: " + retriever.collections);
        require(retriever.collections.get(0).equals(COLLECTION),
                "structural-поиск ушёл не в переданную коллекцию: "
                        + retriever.collections.get(0));
        require(!retriever.collections.contains(STRUCTURAL),
                "structural-поиск ушёл в имя стратегии: " + retriever.collections);
        require(model.commands.size() == 6, "вызовов модели: " + model.commands.size());
        checkCommands(model.commands);

        RagEvaluation.Row first = report.questions().get(0);
        require(first.anchorHit(), "q1: якорь не найден");
        require(first.fixedAnchorHit(), "q1: fixed якорь не найден");
        require(!first.noRagCorrect(), "q1: ответ без RAG признан верным");
        require(first.ragCorrect(), "q1: ответ с RAG признан неверным");
        require(first.errorType() == RagEvaluation.ErrorType.NONE,
                "q1: тип ошибки " + first.errorType());
        require("c1".equals(first.anchorChunkId()), "q1: чанк " + first.anchorChunkId());
        require(first.topChunks().size() == 2, "q1: topChunks " + first.topChunks().size());
        require(first.topChunks().get(0).chunkId().equals("c1"), "q1: порядок topChunks");

        RagEvaluation.Row second = report.questions().get(1);
        require(!second.anchorHit(), "q2: якорь найден");
        require(second.fixedAnchorHit(), "q2: fixed якорь не найден");
        require(!second.ragCorrect(), "q2: ответ с RAG признан верным");
        require(second.errorType() == RagEvaluation.ErrorType.SEARCH,
                "q2: тип ошибки " + second.errorType());
        require("c2".equals(second.anchorChunkId()), "q2: чанк " + second.anchorChunkId());

        RagEvaluation.Row third = report.questions().get(2);
        require(third.anchorHit(), "q3: якорь не найден");
        require(!third.ragCorrect(), "q3: ответ с RAG признан верным");
        require(third.errorType() == RagEvaluation.ErrorType.GENERATION,
                "q3: тип ошибки " + third.errorType());

        RagEvaluation.Summary summary = report.summary();
        require(summary.total() == 3, "summary.total: " + summary.total());
        require(summary.ragCorrect() == 1, "summary.ragCorrect: " + summary.ragCorrect());
        require(summary.noRagCorrect() == 0, "summary.noRagCorrect: " + summary.noRagCorrect());
        require(summary.searchHits() == 2, "summary.searchHits: " + summary.searchHits());
        require(summary.searchMisses() == 1, "summary.searchMisses: " + summary.searchMisses());
        require(summary.generationMisses() == 1,
                "summary.generationMisses: " + summary.generationMisses());
        require(summary.fixedSearchHits() == 3,
                "summary.fixedSearchHits: " + summary.fixedSearchHits());
        require(summary.searchErrors() == 1, "summary.searchErrors: " + summary.searchErrors());
        require(summary.searchErrors() + summary.generationMisses()
                        == summary.total() - summary.ragCorrect(),
                "неверные ответы не разложились на поиск и генерацию");

        require(progress.size() == 3, "событий прогресса: " + progress.size());
        for (int index = 0; index < progress.size(); index++) {
            RagEvaluation.Progress event = progress.get(index);
            require(event.index() == index + 1, "progress.index: " + event.index());
            require(event.total() == 3, "progress.total: " + event.total());
            require(RagEvaluation.PHASE_QUESTION.equals(event.phase()),
                    "progress.phase: " + event.phase());
            require(("q" + (index + 1)).equals(event.questionId()),
                    "progress.questionId: " + event.questionId());
        }

        checkJson(results);
        RagEvaluation.Report loaded = RagEvaluation.load(results);
        require(loaded.questions().size() == 3, "load: строк " + loaded.questions().size());
        require(loaded.summary().ragCorrect() == 1,
                "load: ragCorrect " + loaded.summary().ragCorrect());
        require(loaded.summary().searchMisses() == 1,
                "load: searchMisses " + loaded.summary().searchMisses());
        require(loaded.questions().get(1).errorType() == RagEvaluation.ErrorType.SEARCH,
                "load: q2 errorType " + loaded.questions().get(1).errorType());
        require(loaded.questions().get(2).errorType() == RagEvaluation.ErrorType.GENERATION,
                "load: q3 errorType " + loaded.questions().get(2).errorType());
        require(loaded.questions().get(0).topChunks()
                        .equals(report.questions().get(0).topChunks()),
                "load: topChunks не совпадают");
        require("fake-model".equals(loaded.model()), "load: model " + loaded.model());
    }

    private static void checkCommands(List<ChatCommand> commands) {
        for (ChatCommand command : commands) {
            require("rag-eval".equals(command.purpose()), "purpose: " + command.purpose());
            require(command.temperature() == 0.0, "temperature: " + command.temperature());
            require(command.maxTokens() == 300, "maxTokens: " + command.maxTokens());
            require(!command.stream(), "stream включён");
            require(command.tools().isEmpty(), "tools не пусты");
            require(command.stop().isEmpty(), "stop не пуст");
            require(command.messages().size() == 2,
                    "сообщений: " + command.messages().size());
            require(command.messages().get(0).role() == Role.SYSTEM, "нет SYSTEM");
            require(command.messages().get(1).role() == Role.USER, "нет USER");
            require(command.messages().get(0).createdAt() != null, "нет createdAt у SYSTEM");
            require(command.messages().get(1).createdAt() != null, "нет createdAt у USER");
            require(command.messages().get(0).toolCalls().isEmpty(), "toolCalls у SYSTEM");
            require(command.messages().get(1).toolCalls().isEmpty(), "toolCalls у USER");
        }
        ChatCommand noRag = commands.get(0);
        require("Когда основана Москва?".equals(noRag.messages().get(1).content()),
                "вопрос без RAG: " + noRag.messages().get(1).content());
        require(!noRag.messages().get(0).content().contains("Фрагменты"),
                "в промпте без RAG есть фрагменты");
        ChatCommand rag = commands.get(1);
        require(rag.messages().get(0).content().contains(RagPromptBuilder.NO_ANSWER),
                "в промпте с RAG нет инструкции");
        require(rag.messages().get(0).content().contains("1147"),
                "в промпте с RAG нет текста чанка");
        ChatCommand secondRag = commands.get(3);
        require(!secondRag.messages().get(0).content().contains("Санкт-Петербург"),
                "в промпт q2 попал чанк вне topK");
    }

    private static void checkJson(Path results) throws IOException {
        require(Files.isRegularFile(results), "JSON-отчёт не создан");
        JsonNode json = new ObjectMapper().readTree(
                Files.readString(results, StandardCharsets.UTF_8));
        require(json.hasNonNull("generatedAt"), "JSON: нет generatedAt");
        require("fake-model".equals(json.get("model").asText()),
                "JSON: model " + json.get("model").asText());
        require(STRUCTURAL.equals(json.get("strategy").asText()),
                "JSON: strategy " + json.get("strategy").asText());
        require(json.get("topK").asInt() == 5, "JSON: topK " + json.get("topK").asInt());
        require(STRUCTURAL.equals(json.get("index").get("strategy").asText()),
                "JSON: index.strategy");
        require(json.get("index").get("chunks").asInt() == 3,
                "JSON: index.chunks " + json.get("index").get("chunks").asInt());

        JsonNode questions = json.get("questions");
        require(questions.size() == 3, "JSON: вопросов " + questions.size());
        JsonNode first = questions.get(0);
        require("q1".equals(first.get("id").asText()), "JSON: id " + first.get("id").asText());
        require(first.get("anchorHit").asBoolean(), "JSON: anchorHit");
        require(first.get("fixedAnchorHit").asBoolean(), "JSON: fixedAnchorHit");
        require("NONE".equals(first.get("errorType").asText()),
                "JSON: errorType " + first.get("errorType").asText());
        require("c1".equals(first.get("anchorChunkId").asText()),
                "JSON: anchorChunkId " + first.get("anchorChunkId").asText());
        require(first.has("question") && first.has("source") && first.has("expected"),
                "JSON: нет полей вопроса");
        require(first.has("noRagAnswer") && first.has("ragAnswer")
                        && first.has("noRagCorrect") && first.has("ragCorrect"),
                "JSON: нет ответов/флагов");
        require(first.get("topChunks").size() == 2,
                "JSON: topChunks " + first.get("topChunks").size());
        JsonNode topChunk = first.get("topChunks").get(0);
        require(topChunk.has("chunkId") && topChunk.has("title")
                        && topChunk.has("section") && topChunk.has("score"),
                "JSON: неполный topChunk " + topChunk);
        require(!topChunk.has("text"), "JSON: в topChunks попал полный текст чанка");

        JsonNode summary = json.get("summary");
        require(summary.get("total").asInt() == 3, "JSON: summary.total");
        require(summary.get("ragCorrect").asInt() == 1, "JSON: summary.ragCorrect");
        require(summary.get("noRagCorrect").asInt() == 0, "JSON: summary.noRagCorrect");
        require(summary.get("searchHits").asInt() == 2, "JSON: summary.searchHits");
        require(summary.get("searchMisses").asInt() == 1, "JSON: summary.searchMisses");
        require(summary.get("generationMisses").asInt() == 1,
                "JSON: summary.generationMisses");
        require(summary.get("fixedSearchHits").asInt() == 3,
                "JSON: summary.fixedSearchHits");
    }

    private static void loadErrors(Path root) throws IOException {
        RagEvalException missing = expectRagEval(() ->
                RagEvaluation.load(root.resolve("missing.json")));
        require(missing.getMessage().contains("не найден"),
                "load missing: " + missing.getMessage());

        Path broken = root.resolve("broken.json");
        Files.writeString(broken, "{", StandardCharsets.UTF_8);
        RagEvalException invalid = expectRagEval(() -> RagEvaluation.load(broken));
        require(invalid.getMessage().contains("JSON"),
                "load broken: " + invalid.getMessage());
    }

    private static void validationBeforeLlm(Path root) {
        FakeModel model = modelWithAnswers();
        FakeRetriever retriever = retriever();
        FakeStore store = store();
        RagEvalQuestion bad = new RagEvalQuestion("qbad", "Вопрос?", SOURCE,
                "c1", "якоря нет в индексе", "Ожидание", List.of(List.of("факт")));
        Path results = root.resolve("bad.json");
        RagEvaluation evaluation = new RagEvaluation(model, retriever, store,
                STRUCTURAL, COLLECTION, FIXED, 5, results);

        RagEvalException error = expectRagEval(() ->
                evaluation.run(List.of(bad), progress -> {
                }));
        require(error.getMessage().contains("якорь не найден"),
                "сообщение: " + error.getMessage());
        require(model.commands.isEmpty(), "модель вызвана до валидации");
        require(retriever.embedCalls == 0, "эмбеддинг вызван до валидации");
        require(retriever.collections.isEmpty(), "поиск выполнен до валидации");
        require(Files.notExists(results), "отчёт сохранён при ошибке валидации");
    }

    private static List<RagEvalQuestion> questions() {
        return List.of(
                question("q1", "Когда основана Москва?", "c1", "1147",
                        "Москва основана в 1147 году", "москв"),
                question("q2", "Кто основал Санкт-Петербург?", "c2", "Пётр",
                        "Пётр I основал Санкт-Петербург", "петербург"),
                question("q3", "Кто руководил Куликовской битвой?", "c3", "Куликов",
                        "Дмитрий Донской", "дмитри"));
    }

    private static RagEvalQuestion question(String id, String text, String chunkId,
                                            String anchor, String expected, String... facts) {
        List<List<String>> groups = new ArrayList<>(facts.length);
        for (String fact : facts) {
            groups.add(List.of(fact));
        }
        return new RagEvalQuestion(id, text, SOURCE, chunkId, anchor, expected, groups);
    }

    private static FakeStore store() {
        FakeStore store = new FakeStore();
        store.chunks.put(STRUCTURAL, List.of(
                chunk("c1", "В 1147 году Юрий Долгорукий основал Москву."),
                chunk("c2", "Пётр I основал Санкт-Петербург в 1703 году."),
                chunk("c3", "Куликовская битва произошла в 1380 году "
                        + "под руководством Дмитрия Донского.")));
        return store;
    }

    private static IndexedChunk chunk(String id, String text) {
        return new IndexedChunk(STRUCTURAL, SOURCE, "book.md", "Раздел 1",
                id, 0, text, text.length());
    }

    private static FakeRetriever retriever() {
        FakeRetriever retriever = new FakeRetriever();
        ScoredChunk first = scored("c1", "В 1147 году Юрий Долгорукий основал Москву.", 0.91);
        ScoredChunk second = scored("c2", "Пётр I основал Санкт-Петербург в 1703 году.",
                0.72);
        ScoredChunk third = scored("c3", "Куликовская битва произошла в 1380 году "
                + "под руководством Дмитрия Донского.", 0.65);
        retriever.results.put(COLLECTION, List.of(first, third));
        retriever.results.put(FIXED, List.of(first, second, third));
        return retriever;
    }

    private static ScoredChunk scored(String id, String text, double score) {
        return new ScoredChunk(id, STRUCTURAL, SOURCE, "book.md", "Раздел 1", text, score);
    }

    private static FakeModel modelWithAnswers() {
        FakeModel model = new FakeModel();
        model.answers.addAll(List.of(
                "Не знаю.",
                "В 1147 году Юрий Долгорукий основал Москву.",
                "Не знаю.",
                "Не знаю.",
                "Не знаю.",
                "Битва была в 1380 году."));
        return model;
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

    private static final class FakeRetriever implements RagRetriever {

        final Map<String, List<ScoredChunk>> results = new LinkedHashMap<>();
        final List<String> collections = new ArrayList<>();
        final List<float[]> vectors = new ArrayList<>();
        int embedCalls;

        @Override
        public float[] embed(String question) {
            embedCalls++;
            return new float[]{0.1f, 0.2f, 0.3f};
        }

        @Override
        public List<ScoredChunk> search(float[] vector, String collection) {
            vectors.add(vector);
            collections.add(collection);
            return results.getOrDefault(collection, List.of());
        }

        @Override
        public List<ScoredChunk> retrieve(String question, String collection) {
            return search(embed(question), collection);
        }
    }

    private static final class FakeModel implements ModelPort {

        final Deque<String> answers = new ArrayDeque<>();
        final List<ChatCommand> commands = new ArrayList<>();

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake-model", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            commands.add(command);
            if (answers.isEmpty()) {
                throw new AssertionError("очередь ответов модели пуста");
            }
            return new ChatResult(answers.removeFirst(), List.of(), "stop", null);
        }
    }

    private static final class FakeStore implements DocumentIndexStore {

        final Map<String, List<IndexedChunk>> chunks = new LinkedHashMap<>();

        @Override
        public void replaceStrategy(String strategy, List<IndexedChunk> strategyChunks,
                                    List<float[]> vectors, String model, int dim) {
            throw new UnsupportedOperationException("прогон не должен писать в индекс");
        }

        @Override
        public List<IndexedChunk> readChunks(String strategy) {
            return chunks.getOrDefault(strategy, List.of());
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
            return chunks.containsKey(strategy);
        }
    }
}
