package ru.pyshkov.huginn.agent.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.catalog.ToolBinding;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.catalog.ToolKind;
import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.AgentSettings;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.ToolCall;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.ToolSpec;
import ru.pyshkov.huginn.core.Usage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Проверка цепочки: один шаг на запрос, продолжение из истории, guard и ответ. */
public final class PipelineGuardSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PROCESS = "doc-brief";
    private static final String TITLE = "Выжимка по документам";

    public static void main(String[] args) throws Exception {
        configChecks();
        segmentChecks();
        runtimeChecks();
        System.out.println("PipelineGuardSelfTest OK");
    }

    private static void configChecks() throws Exception {
        Path file = Files.createTempFile("pipelines", ".json");
        Files.writeString(file, """
                {"version":1,"default":"doc-brief","processes":[
                  {"id":"doc-brief","title":"Выжимка по документам","server":"pipeline",
                   "steps":[{"tool":"search","args":{"limit":3}},
                            {"tool":"summarize"},{"tool":"save_to_file"}]},
                  {"id":"digest","title":"Дайджест","server":"pipeline",
                   "steps":[{"tool":"search"},{"tool":"summarize"}]}
                ]}
                """);
        PipelineConfig config = PipelineConfig.load(file);
        PipelineDefinition definition = config.defaultProcess();
        require(PROCESS.equals(definition.id()), "процесс по умолчанию");
        require(definition.size() == 3, "три шага");
        require(Integer.valueOf(3).equals(definition.step(0).args().get("limit")),
                "limit из конфигурации");
        require(config.processes().size() == 2, "два процесса");

        Path broken = Files.createTempFile("pipelines-broken", ".json");
        Files.writeString(broken, "{\"processes\":[{\"id\":\"BAD\",\"steps\":[]}]}");
        require(PipelineConfig.load(broken).processes().isEmpty(), "битый конфиг");
        require(PipelineConfig.load(broken).defaultProcess().empty(), "пустой процесс");
    }

    private static void segmentChecks() {
        ToolBinding search = binding("search", "pipeline", null);
        ToolBinding summarize = binding("summarize", "pipeline", null);
        ToolBinding save = binding("save_to_file", "pipeline", null);

        PipelineTurn first = new PipelineTurn(definition());
        PipelineTurn.Prepared opened = first.prepare(search, node());
        require(!opened.blocked(), "search разрешён");
        require(PROCESS.equals(opened.arguments().path("process").asText()), "process подставлен");
        require(3 == opened.arguments().path("limit").asInt(), "limit подставлен");
        first.after("search", result("search", searchOk()));
        require(first.state() == PipelineTurn.State.RUNNING, "первый шаг выполнен, цепочка идёт");
        require(first.line().isBlank(), "у идущей цепочки нет строки итога");
        PipelineTurn.Prepared second = first.prepare(summarize, node());
        require(second.blocked(), "второй шаг в том же запросе отклонён");
        require(second.reason().contains("один шаг"), second.reason());

        PipelineTurn resumed = PipelineTurn.resume(definition(), history(searchOk()));
        require(resumed.state() == PipelineTurn.State.RUNNING, "resume продолжает цепочку");
        require("summarize".equals(resumed.nextTool()), "resume видит следующий шаг");
        PipelineTurn.Prepared next = resumed.prepare(summarize, node());
        require("s1".equals(next.arguments().path("parentStepId").asText()),
                "parent из истории");
        resumed.after("summarize", result("summarize", summarizeEmpty()));
        require(resumed.state() == PipelineTurn.State.STOPPED, "EMPTY останавливает");
        require(resumed.line().contains("остановлена на шаге 2 из 3"), resumed.line());
        require("EMPTY".equals(resumed.snapshot().steps().get(1).status()), "шаг 2 EMPTY");
        require("SKIPPED".equals(resumed.snapshot().steps().get(2).status()), "шаг 3 пропущен");

        require(resumed.honest("Выжимка сохранена.").startsWith("Результат не создан"),
                "женский род сохранена");
        require(resumed.honest("Файл готов.").startsWith("Результат не создан"),
                "краткая форма готов");
        require(resumed.honest("Сохранение выполнено.").startsWith("Результат не создан"),
                "выполнено — успех");
        require(resumed.honest("Цепочка завершена.").startsWith("Результат не создан"),
                "завершена — успех");
        require(resumed.honest("Процесс завершён.").startsWith("Результат не создан"),
                "завершён с ё — успех");
        require("Файл не создан.".equals(resumed.honest("Файл не создан.")),
                "не создан остаётся");
        require("Выжимка не была создана.".equals(resumed.honest("Выжимка не была создана.")),
                "не была создана остаётся");
        require("Сохранение не выполнено.".equals(resumed.honest("Сохранение не выполнено.")),
                "существительное не считается успехом");

        PipelineTurn done = PipelineTurn.resume(definition(),
                history(searchOk(), summarizeOk(), saveOk()));
        require(done.state() == PipelineTurn.State.DONE, "DONE");
        require(done.line().contains("3/3 OK"), done.line());
        require(done.line().contains("/data/out/x.md"), done.line());
        require(done.prepare(save, node()).blocked(), "после DONE нельзя");

        PipelineTurn newChain = PipelineTurn.resume(definition(),
                history(searchOk(), summarizeOk(), saveOk()));
        PipelineTurn.Prepared restart = newChain.prepare(search, node());
        require(!restart.blocked(), "после DONE новый поиск разрешён");
        require(PROCESS.equals(restart.arguments().path("process").asText()), "process новой");
        newChain.after("search", result("search", searchOk()));
        require(newChain.state() == PipelineTurn.State.RUNNING, "новая цепочка идёт");
        require("PENDING".equals(newChain.snapshot().steps().get(1).status()),
                "прогресс сброшен");

        PipelineTurn saveFail = PipelineTurn.resume(definition(),
                history(searchOk(), summarizeOk()));
        PipelineTurn.Prepared savePrepared = saveFail.prepare(save, node());
        require("s2".equals(savePrepared.arguments().path("parentStepId").asText()),
                "parent s2");
        saveFail.after("save_to_file", result("save_to_file", saveError()));
        require(saveFail.state() == PipelineTurn.State.STOPPED, "сбой шага 3");
        require(saveFail.line().contains("остановлена на шаге 3 из 3"), saveFail.line());

        PipelineTurn blocked = new PipelineTurn(definition());
        PipelineTurn.Prepared saveFirst = blocked.prepare(save, node());
        require(saveFirst.blocked(), "save первым отклонён");
        require(blocked.line().contains("вызов save_to_file отклонён"), blocked.line());

        PipelineTurn summarizeFirst = new PipelineTurn(definition());
        require(summarizeFirst.prepare(summarize, node()).blocked(),
                "summarize первым отклонён");
        require(summarizeFirst.line().contains("вызов summarize отклонён"),
                summarizeFirst.line());

        PipelineTurn limited = new PipelineTurn(definition());
        ObjectNode withLimit = node();
        withLimit.put("limit", 5);
        require(3 == limited.prepare(search, withLimit).arguments().path("limit").asInt(),
                "limit модели перекрыт");

        PipelineTurn failure = new PipelineTurn(definition());
        failure.prepare(search, node());
        failure.after("search", result("search", "{\"stepId\":null,\"process\":\"doc-brief\","
                + "\"status\":\"ERROR\",\"canProceed\":false,"
                + "\"comment\":\"Ошибка: тема не задана\",\"data\":{}}"));
        require(failure.state() == PipelineTurn.State.STOPPED, "сбой валидации");
        require(failure.line().contains("Ошибка: тема не задана"), failure.line());
        require(!failure.line().contains("stepId"), "сырой JSON в строке: " + failure.line());

        PipelineTurn foreign = resumedTurn();
        foreign.after("search", result("search", envelope("s1", "other", null, "search",
                "OK", true, "найдено", "{}")));
        require(foreign.state() == PipelineTurn.State.STOPPED, "чужой процесс");
        require(foreign.line().contains("принадлежит процессу other"), foreign.line());

        PipelineTurn broken = resumedTurn();
        broken.after("search", result("search", "не json"));
        require(broken.state() == PipelineTurn.State.STOPPED, "битый результат");
        require(broken.line().contains("нарушен контракт шага"), broken.line());

        PipelineTurn interrupted = resumedTurn();
        interrupted.after("search", result("search", searchOk()));
        interrupted.interrupted("сбой модели");
        require(interrupted.state() == PipelineTurn.State.INCOMPLETE, "прерван");
        require(interrupted.line().contains("ход прерван: сбой модели"), interrupted.line());

        PipelineTurn wrongSource = new PipelineTurn(definition());
        require(!wrongSource.handles(binding("search", "local", null)),
                "локальный одноимённый инструмент не шаг");
    }

    private static void runtimeChecks() {
        FakeTool search = new FakeTool("search");
        FakeTool summarize = new FakeTool("summarize");
        FakeTool save = new FakeTool("save_to_file");
        ToolCatalog catalog = new ToolCatalog(List.of(
                ToolBinding.mcp(search, "pipeline"),
                ToolBinding.mcp(summarize, "pipeline"),
                ToolBinding.mcp(save, "pipeline")));
        search.reply(searchOk());
        summarize.reply(summarizeOk());
        save.reply(saveOk());

        ScriptedModel model = new ScriptedModel(
                tool("c1", "search"), finalAnswer("Нашёл документы."),
                tool("c2", "summarize"), finalAnswer("Выжимка готова."),
                tool("c3", "save_to_file"), finalAnswer("Готово."));
        DefaultAgentRuntime runtime = runtime(model, catalog);
        List<AgentEvent> firstEvents = new ArrayList<>();
        var first = runtime.run(session(), "Найди документы по теме «протокол MCP»",
                firstEvents::add);
        require("Нашёл документы.".equals(first.content()), first.content());
        require(!first.content().contains("Цепочка"), "у первого шага нет строки итога");
        require(search.calls() == 1, "поиск вызван один раз");

        List<AgentEvent> secondEvents = new ArrayList<>();
        var second = runtime.run(first.session(), "Сделай выжимку", secondEvents::add);
        require("Выжимка готова.".equals(second.content()), second.content());
        require(!second.content().contains("Цепочка"), "у второго шага нет строки итога");
        require("s1".equals(summarize.last().path("parentStepId").asText()),
                "parent из истории: " + summarize.last());

        List<AgentEvent> thirdEvents = new ArrayList<>();
        var third = runtime.run(second.session(), "Сохрани выжимку в файл", thirdEvents::add);
        require(third.content().startsWith("Цепочка «" + TITLE + "» завершена: 3/3 OK"),
                third.content());
        require(third.content().endsWith("Готово."), third.content());
        require("s2".equals(save.last().path("parentStepId").asText()),
                "parent шага 3: " + save.last());
        require(thirdEvents.stream().filter(e -> e instanceof AgentEvent.PipelineUpdated)
                .anyMatch(e -> "DONE".equals(((AgentEvent.PipelineUpdated) e)
                        .state().state())), "DONE в событиях");
        require(thirdEvents.stream().filter(e -> e instanceof AgentEvent.PipelineUpdated)
                .count() == 2, "два события на шаг и финал");

        FakeTool eagerSearch = new FakeTool("search");
        FakeTool eagerSummarize = new FakeTool("summarize");
        eagerSearch.reply(searchOk());
        ToolCatalog eagerCatalog = new ToolCatalog(List.of(
                ToolBinding.mcp(eagerSearch, "pipeline"),
                ToolBinding.mcp(eagerSummarize, "pipeline"),
                ToolBinding.mcp(new FakeTool("save_to_file"), "pipeline")));
        ScriptedModel eager = new ScriptedModel(tool("c1", "search"),
                tool("c2", "summarize"), finalAnswer("Дальше — по новой просьбе."));
        List<AgentEvent> eagerEvents = new ArrayList<>();
        var eagerResult = runtime(eager, eagerCatalog).run(session(), "Найди документы",
                eagerEvents::add);
        require(eagerSummarize.calls() == 0, "второй шаг в том же запросе не выполняется");
        require(eagerResult.content().contains("Дальше — по новой просьбе"), eagerResult.content());
        require(eagerResult.session().messages().stream().anyMatch(message ->
                message.role() == Role.TOOL && message.content().contains("один шаг")),
                "модель получила отказ одного шага");

        FakeTool emptySearch = new FakeTool("search");
        emptySearch.reply(envelope("e1", PROCESS, null, "search", "EMPTY", false,
                "по теме «борщ» документов не найдено", "{}"));
        FakeTool emptySummarize = new FakeTool("summarize");
        FakeTool emptySave = new FakeTool("save_to_file");
        ToolCatalog emptyCatalog = new ToolCatalog(List.of(
                ToolBinding.mcp(emptySearch, "pipeline"),
                ToolBinding.mcp(emptySummarize, "pipeline"),
                ToolBinding.mcp(emptySave, "pipeline")));
        ScriptedModel emptyModel = new ScriptedModel(tool("c1", "search"),
                finalAnswer("Документов нет."));
        var empty = runtime(emptyModel, emptyCatalog).run(session(), "Выжимка про борщ",
                e -> {
                });
        require(empty.content().contains("остановлена на шаге 1 из 3 (search)"),
                empty.content());
        require(empty.content().contains("Документов нет."), empty.content());
        require(emptySummarize.calls() == 0 && emptySave.calls() == 0,
                "после EMPTY следующие не вызываются");

        FakeTool claimSearch = new FakeTool("search");
        claimSearch.reply(envelope("e1", PROCESS, null, "search", "EMPTY", false,
                "документов не найдено", "{}"));
        ToolCatalog claimCatalog = new ToolCatalog(List.of(
                ToolBinding.mcp(claimSearch, "pipeline"),
                ToolBinding.mcp(new FakeTool("summarize"), "pipeline"),
                ToolBinding.mcp(new FakeTool("save_to_file"), "pipeline")));
        ScriptedModel claimModel = new ScriptedModel(tool("c1", "search"),
                finalAnswer("Выжимка сохранена."));
        var claim = runtime(claimModel, claimCatalog).run(session(), "Выжимка", e -> {
        });
        require(claim.content().contains("Результат не создан"), claim.content());
        require(!claim.content().contains("Выжимка сохранена."), claim.content());

        FakeTool firstSave = new FakeTool("save_to_file");
        ToolCatalog firstSaveCatalog = new ToolCatalog(List.of(
                ToolBinding.mcp(new FakeTool("search"), "pipeline"),
                ToolBinding.mcp(new FakeTool("summarize"), "pipeline"),
                ToolBinding.mcp(firstSave, "pipeline")));
        ScriptedModel firstSaveModel = new ScriptedModel(tool("c1", "save_to_file"),
                finalAnswer("Сначала нужен поиск."));
        var firstSaveResult = runtime(firstSaveModel, firstSaveCatalog)
                .run(session(), "Сохрани выжимку", e -> {
                });
        require(firstSaveResult.content().contains("вызов save_to_file отклонён"),
                firstSaveResult.content());
        require(firstSave.calls() == 0, "save не должен выполниться");

        FakeTool brokenSearch = new FakeTool("search");
        brokenSearch.reply(searchOk());
        ToolCatalog brokenCatalog = new ToolCatalog(List.of(
                ToolBinding.mcp(brokenSearch, "pipeline"),
                ToolBinding.mcp(new FakeTool("summarize"), "pipeline"),
                ToolBinding.mcp(new FakeTool("save_to_file"), "pipeline")));
        ScriptedModel brokenModel = new ScriptedModel(tool("c1", "search"),
                ScriptedModel.FAIL);
        List<AgentEvent> brokenEvents = new ArrayList<>();
        boolean failed = false;
        try {
            runtime(brokenModel, brokenCatalog).run(session(), "Выжимка", brokenEvents::add);
        } catch (RuntimeException e) {
            failed = true;
        }
        require(failed, "исключение модели");
        require(brokenEvents.stream().filter(e -> e instanceof AgentEvent.PipelineUpdated)
                .anyMatch(e -> "INCOMPLETE".equals(((AgentEvent.PipelineUpdated) e)
                        .state().state())), "INCOMPLETE в finally");

        ScriptedModel plainModel = new ScriptedModel(finalAnswer("Просто ответ."));
        List<AgentEvent> plainEvents = new ArrayList<>();
        var plain = runtime(plainModel, ToolCatalog.ofLocal(List.of()))
                .run(session(), "Привет", plainEvents::add);
        require("Просто ответ.".equals(plain.content()), plain.content());
        require(plainEvents.stream().noneMatch(e -> e instanceof AgentEvent.PipelineUpdated),
                "обычный чат без событий цепочки");

        FakeTool localSearch = new FakeTool("search");
        ToolCatalog unavailable = new ToolCatalog(List.of(ToolBinding.local(localSearch)));
        ScriptedModel unavailableModel = new ScriptedModel(tool("c1", "search"),
                finalAnswer("Документы недоступны."));
        var unavailableResult = runtime(unavailableModel, unavailable)
                .run(session(), "Выжимка", e -> {
                });
        require("Документы недоступны.".equals(unavailableResult.content()),
                unavailableResult.content());
    }

    // ------------------------------------------------------------ helpers

    private static DefaultAgentRuntime runtime(ModelPort model, ToolCatalog catalog) {
        return new DefaultAgentRuntime(model, catalog, java.time.Clock.systemDefaultZone(),
                "system", AgentSettings.defaults(), null, null, null, null, 0, definition());
    }

    private static PipelineTurn resumedTurn() {
        PipelineTurn turn = new PipelineTurn(definition());
        turn.prepare(binding("search", "pipeline", null), node());
        return turn;
    }

    private static PipelineDefinition definition() {
        return new PipelineDefinition(PROCESS, TITLE, "pipeline", List.of(
                new PipelineStep(0, "search", Map.of("limit", 3)),
                new PipelineStep(1, "summarize", Map.of()),
                new PipelineStep(2, "save_to_file", Map.of())));
    }

    private static ToolBinding binding(String name, String source, ToolPort port) {
        ToolPort tool = port == null ? new FakeTool(name) : port;
        return new ToolBinding(name, ToolKind.MCP, source, tool);
    }

    private static List<AgentMessage> history(String... envelopes) {
        List<AgentMessage> messages = new ArrayList<>();
        int index = 0;
        for (String content : envelopes) {
            messages.add(new AgentMessage("m" + index, Role.TOOL, content, List.of(),
                    "c" + index, "tool", null, Instant.now()));
            index++;
        }
        return messages;
    }

    private static ToolResult result(String name, String content) {
        return new ToolResult(null, name, content, content.contains("\"status\":\"ERROR\""));
    }

    private static String searchOk() {
        return envelope("s1", PROCESS, null, "search", "OK", true,
                "найдено документов: 1", "{\"count\":1}");
    }

    private static String summarizeOk() {
        return envelope("s2", PROCESS, "s1", "summarize", "OK", true, "выжимка",
                "{\"docs\":[\"mcp-protocol\"],\"chars\":10,\"sha256\":\"abc\"}");
    }

    private static String summarizeEmpty() {
        return envelope("s2", PROCESS, "s1", "summarize", "EMPTY", false,
                "по теме «борщ» документов не найдено", "{}");
    }

    private static String saveOk() {
        return envelope("s3", PROCESS, "s2", "save_to_file", "OK", true,
                "файл сохранён", "{\"file\":\"/data/out/x.md\",\"sha256\":\"abc\"}");
    }

    private static String saveError() {
        return envelope("s3", PROCESS, "s2", "save_to_file", "ERROR", false,
                "Ошибка записи файла: нет прав", "{}");
    }

    private static String envelope(String stepId, String process, String parent, String tool,
                                   String status, boolean canProceed, String comment,
                                   String data) {
        return "{\"stepId\":\"" + stepId + "\",\"process\":\"" + process + "\","
                + "\"parentStepId\":" + (parent == null ? "null" : "\"" + parent + "\"") + ","
                + "\"tool\":\"" + tool + "\",\"status\":\"" + status + "\","
                + "\"canProceed\":" + canProceed + ",\"comment\":\"" + comment + "\","
                + "\"reused\":false,\"durationMs\":5,\"data\":" + data + "}";
    }

    private static ObjectNode node() {
        return JsonNodeFactory.instance.objectNode();
    }

    private static AgentSession session() {
        return new AgentSession("s", "test", Mode.LOCAL, "fake", "full", List.of(),
                Map.of(), null, 0, AgentLimits.defaults(), Instant.now(), Instant.now());
    }

    private static ToolCall tool(String id, String name) {
        return new ToolCall(id, name, node());
    }

    private static ChatResult finalAnswer(String text) {
        return new ChatResult(text, List.of(), "stop", new Usage(10, 5, null, 10L));
    }

    private static final class ScriptedModel implements ModelPort {

        private static final Object FAIL = new Object();

        private final Deque<Object> script = new ArrayDeque<>();
        private int calls;

        private ScriptedModel(Object... items) {
            script.addAll(List.of(items));
        }

        private int calls() {
            return calls;
        }

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(true, false, true, false, false, false), 8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return chat(command, event -> {
            });
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            calls++;
            Object next = script.poll();
            if (next == null) {
                throw new IllegalStateException("сценарий модели исчерпан");
            }
            if (next == FAIL) {
                throw new IllegalStateException("сбой модели");
            }
            if (next instanceof ToolCall call) {
                return new ChatResult("", List.of(call), "stop", new Usage(10, 5, null, 10L));
            }
            return (ChatResult) next;
        }
    }

    private static final class FakeTool implements ToolPort {

        private final String name;
        private final Deque<String> replies = new ArrayDeque<>();
        private final List<JsonNode> arguments = new ArrayList<>();
        private int calls;

        private FakeTool(String name) {
            this.name = name;
        }

        private void reply(String response) {
            replies.add(response);
        }

        private int calls() {
            return calls;
        }

        private JsonNode last() {
            return arguments.isEmpty() ? JSON.createObjectNode()
                    : arguments.get(arguments.size() - 1);
        }

        @Override
        public ToolSpec spec() {
            ObjectNode schema = JSON.createObjectNode();
            schema.put("type", "object");
            schema.putObject("properties");
            return new ToolSpec(name, name, schema);
        }

        @Override
        public ToolResult execute(JsonNode args, ToolContext context) {
            calls++;
            arguments.add(args == null ? JSON.createObjectNode() : args.deepCopy());
            String response = replies.isEmpty() ? "{}" : replies.poll();
            return new ToolResult(null, name, response, response.contains("\"status\":\"ERROR\""));
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
