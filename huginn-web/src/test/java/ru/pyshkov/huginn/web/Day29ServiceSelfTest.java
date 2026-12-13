package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.pyshkov.huginn.agent.AgentService;
import ru.pyshkov.huginn.agent.InMemoryConversationStore;
import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.EmbeddingPort;
import ru.pyshkov.huginn.agent.index.IndexedChunk;
import ru.pyshkov.huginn.agent.model.ModelSwitchService;
import ru.pyshkov.huginn.agent.rag.RagAnswer;
import ru.pyshkov.huginn.agent.rag.RagService;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;
import ru.pyshkov.huginn.agent.rag.VectorIndexPort;
import ru.pyshkov.huginn.agent.rag.VectorPoint;
import ru.pyshkov.huginn.agent.rag.bench.Day29Config;
import ru.pyshkov.huginn.agent.rag.bench.Day29ConfigLoader;
import ru.pyshkov.huginn.agent.rag.bench.Day29MemoryProbe;
import ru.pyshkov.huginn.agent.rag.bench.Day29ModelSwitch;
import ru.pyshkov.huginn.agent.rag.bench.Day29Report;
import ru.pyshkov.huginn.agent.rag.bench.Day29ReportStore;
import ru.pyshkov.huginn.agent.rag.bench.Day29Result;
import ru.pyshkov.huginn.agent.rag.control.RagControlRetriever;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.GenerationCancelledException;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.Usage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** Самотест сервиса прогона Дня 29 на фейковых зависимостях. */
public final class Day29ServiceSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SOURCE = "data/documents/book.md";

    public static void main(String[] args) throws Exception {
        realConfigs();
        fullRun();
        startupAlreadyUnloaded();
        startupUnloadFailure();
        invalidAnswer();
        contentOnlyAnswer();
        emptyRagContext();
        ragContextTruncation();
        ramIsolation();
        demoRun();
        stopRun();
        modelFailure();
        sequenceFailure();
        cancellation();
        eventCancellation();
        warmFailure();
        missingModel();
        chatControllerIntegration();
        System.out.println("Day29ServiceSelfTest OK");
    }

    private static void realConfigs() {
        Path file = Path.of("config/day29/rag.json");
        require(Files.isRegularFile(file), "config/day29/rag.json не создан");
        RagConfig config = new RagConfigLoader().load(file);
        require(config.usable(), "day29 rag.json: " + config.problem());
        require("data/day21-index.db".equals(config.indexDb()),
                "day29 indexDb: " + config.indexDb());
        require("config/day29/rag-eval.json".equals(config.evalQuestions()),
                "day29 evalQuestions: " + config.evalQuestions());
        require("data/day29/legacy-eval.json".equals(config.evalResults()),
                "day29 evalResults: " + config.evalResults());
        require("huginn_structural".equals(config.collection()), "collection");
        require("huginn_fixed".equals(config.fixedCollection()), "fixedCollection");
        require(config.topK() == 5, "topK: " + config.topK());
    }

    private static void fullRun() throws Exception {
        Fixture fixture = new Fixture("full");
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Service.Status idle = service.status();
            require(idle.available(), "idle.available: " + idle.problem());
            require("idle".equals(idle.status()), "idle.status: " + idle.status());
            require(idle.variantCount() == 7, "idle.variantCount");
            require(idle.questionCount() == 10, "idle.questionCount");

            Day29Service.StartResponse start = service.start(session.id());
            require(start.plan().size() == 70, "план: " + start.plan().size());
            require(start.questionCount() == 10, "start.questionCount");
            require(start.variants().size() == 7, "start.variants");
            require("v1".equals(start.plan().get(0).variantId()), "plan[0].variant");
            require("q1".equals(start.plan().get(0).questionId()), "plan[0].question");
            require("v2".equals(start.plan().get(10).variantId()),
                    "plan[10].variant: " + start.plan().get(10).variantId());
            require(service.active(), "active после start");
            require("running".equals(service.status().status()), "status running");
            require(service.status().questionCount() == 10, "running questionCount");
            expectConflict(() -> service.start(session.id()));

            RecordingSink sink = new RecordingSink();
            for (Day29Service.PlanEntry entry : start.plan()) {
                service.answerTurn(session.id(), entry.questionText(), sink,
                        event -> {
                        });
            }
            Day29Service.Status done = service.status();
            require(!done.active(), "active после финиша");
            require("completed".equals(done.status()), "status: " + done.status());
            require(done.available(), "completed.available: " + done.problem());
            require(done.variantIndex() == 6, "variantIndex: " + done.variantIndex());
            require(done.questionIndex() == 9, "questionIndex: " + done.questionIndex());

            AgentSession saved = fixture.store.find(session.id()).orElseThrow();
            require("Оптимизация локальной LLM".equals(saved.title()),
                    "title: " + saved.title());
            require(saved.messages().size() == 140, "сообщений: "
                    + saved.messages().size());
            require(saved.messages().get(0).role() == Role.USER, "первое не USER");
            require(saved.messages().get(1).role() == Role.ASSISTANT,
                    "второе не ASSISTANT");
            require("Вопрос 1?".equals(saved.messages().get(0).content()),
                    "первый вопрос: " + saved.messages().get(0).content());
            Usage usage = saved.messages().get(saved.messages().size() - 1).usage();
            require(usage != null && usage.metrics() != null, "usage истории");
            require("model-7".equals(usage.metrics().model()),
                    "usage.model: " + usage.metrics().model());

            require(sink.count("rag_context") == 70, "rag_context: "
                    + sink.count("rag_context"));
            require(sink.count("rag_evidence") == 70, "rag_evidence: "
                    + sink.count("rag_evidence"));
            require(sink.count("model_delta") == 70, "model_delta: "
                    + sink.count("model_delta"));
            require(sink.count("usage") == 70, "usage-событий: "
                    + sink.count("usage"));
            require(sink.count("final") == 70, "final: " + sink.count("final"));
            Object lastDelta = sink.last("model_delta");
            require(lastDelta instanceof Map<?, ?> map
                            && String.valueOf(map.get("text")).startsWith("факт-"),
                    "model_delta не очищен: " + lastDelta);
            Object evidencePayload = sink.last("rag_evidence");
            RagAnswer evidence = evidencePayload instanceof RagAnswer value
                    ? value : null;
            require(evidence != null, "rag_evidence не RagAnswer: " + evidencePayload);
            require(!evidence.sources().isEmpty(), "rag_evidence без sources");
            require(!evidence.quotes().isEmpty(), "rag_evidence без quotes");
            require("c10".equals(evidence.sources().get(0).chunkId()),
                    "source.chunkId: " + evidence.sources().get(0).chunkId());
            require("c10".equals(evidence.quotes().get(0).chunkId()),
                    "quote.chunkId: " + evidence.quotes().get(0).chunkId());
            require(evidence.verifiedCount() == evidence.quotes().size(),
                    "verifiedCount: " + evidence.verifiedCount());
            require(evidence.unverifiedCount() == 0,
                    "unverifiedCount: " + evidence.unverifiedCount());
            require(evidence.sourcesPresent() && evidence.quotesPresent(),
                    "sourcesPresent/quotesPresent");
            require(!evidence.answer().contains("Источники:")
                            && !evidence.answer().contains("Цитаты:"),
                    "в answer попали служебные заголовки: " + evidence.answer());
            Object finalPayload = sink.last("final");
            Map<?, ?> finalMap = finalPayload instanceof Map<?, ?> value
                    ? value : null;
            require(finalMap != null, "final не Map: " + finalPayload);
            String finalContent = String.valueOf(finalMap.get("content"));
            require(!finalContent.contains("Источники:")
                            && !finalContent.contains("Цитаты:"),
                    "в final попали служебные заголовки: " + finalContent);

            Map<?, ?> rag = asMap(sink.last("rag_context"), "rag_context");
            require("vector".equals(rag.get("mode")),
                    "rag_context.mode: " + rag.get("mode"));
            Map<?, ?> stats = asMap(rag.get("stats"), "rag_context.stats");
            require(((Number) stats.get("context")).intValue() > 0,
                    "rag_context.stats.context: " + stats);
            require(((Number) stats.get("vectorFound")).intValue() > 0,
                    "rag_context.stats.vectorFound: " + stats);
            require(((Number) stats.get("vectorDropped")).intValue() == 0,
                    "rag_context.stats.vectorDropped: " + stats);
            require(((Number) rag.get("threshold")).doubleValue() == 0.0,
                    "rag_context.threshold: " + rag.get("threshold"));

            require(fixture.model.warmCalls == 7, "warmup-вызовов: "
                    + fixture.model.warmCalls);
            require(fixture.model.realCalls == 70, "model-вызовов: "
                    + fixture.model.realCalls);
            require(fixture.model.unloadCalls == 7, "unload-вызовов: "
                    + fixture.model.unloadCalls);
            require(fixture.model.unloadCommands.size() == 7,
                    "unload-команд: " + fixture.model.unloadCommands.size());
            for (ChatCommand command : fixture.model.unloadCommands) {
                require(command.options() != null
                                && "0".equals(command.options().keepAlive()),
                        "unload без keepAlive=0: "
                                + (command.options() == null
                                ? "null" : command.options().keepAlive()));
                require(command.maxTokens() == 1, "unload maxTokens: "
                        + command.maxTokens());
            }
            require(fixture.models.operations.size() == 15,
                    "операций модели: " + fixture.models.operations);
            for (int index = 0; index < 7; index++) {
                String unload = fixture.models.operations.get(2 * index);
                String switched = fixture.models.operations.get(2 * index + 1);
                require(unload.startsWith("unload:"),
                        "перед switch нет unload для варианта " + (index + 1)
                                + ": " + fixture.models.operations);
                require(switched.startsWith("switch:"),
                        "после unload нет switch для варианта " + (index + 1)
                                + ": " + fixture.models.operations);
            }
            require(fixture.models.switches.size() == 8, "переключений: "
                    + fixture.models.switches.size());
            require(fixture.models.switches.get(fixture.models.switches.size() - 1)
                            .startsWith("original:model@4096"),
                    "исходная модель не восстановлена: "
                            + fixture.models.switches.get(fixture.models.switches.size() - 1));

            Day29Report report = new Day29ReportStore().load(fixture.fullPath());
            require("full".equals(report.scenario()), "scenario");
            require(Day29Report.COMPLETED.equals(report.status()), "report.status");
            require(report.results().size() == 70, "report.results: "
                    + report.results().size());
            for (Day29Result result : report.results()) {
                require(result.errors().isEmpty(), "valid result.errors: "
                        + result.errors());
            }
            require(report.summary().size() == 7, "report.summary");
            for (Day29Report.Summary summary : report.summary()) {
                require(summary.total() == 10, "summary total: " + summary.variantId());
                require(summary.correct() == 10, "summary correct: "
                        + summary.variantId());
                require(summary.contentCorrect() == 10, "summary contentCorrect: "
                        + summary.variantId());
                require(!summary.failed(), "summary failed: " + summary.variantId());
                require(summary.ramBytesPeak() > 0, "summary ram: "
                        + summary.variantId());
            }
            require(report.recommendation() != null, "recommendation");
            require("v1".equals(report.recommendation().variantId()),
                    "recommendation: " + report.recommendation().variantId());
            require(report.memoryChoice() != null, "memoryChoice");
            require("v1".equals(report.memoryChoice().variantId()),
                    "memoryChoice: " + report.memoryChoice().variantId());
            require(report.memoryChoice().budgetBytes() == 12884901888L,
                    "memory budget");
            require(report.finishedAt() != null, "finishedAt");
            Path selected = fixture.selectedPath();
            require(Files.isRegularFile(selected), "selected.json не создан");
            String selectedJson = Files.readString(selected, StandardCharsets.UTF_8);
            require(selectedJson.contains("\"scenario\" : \"full\""),
                    "selected scenario: " + selectedJson);
            require(selectedJson.contains("\"model\" : \"model-1\""),
                    "selected model: " + selectedJson);
            require(selectedJson.contains("\"template\" : \"t1\""),
                    "selected template: " + selectedJson);
        } finally {
            fixture.close();
        }
    }

    private static void startupAlreadyUnloaded() throws Exception {
        Fixture fixture = new Fixture("startup-unloaded");
        try {
            fixture.models.running = false;
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            service.start(session.id());
            require(fixture.model.unloadCalls == 0,
                    "лишняя выгрузка уже выгруженной модели: "
                            + fixture.model.unloadCalls);
            require(fixture.models.operations.get(0).startsWith("switch:"),
                    "порядок старта без unload: " + fixture.models.operations);
            require(service.active(), "прогон не активен");
            service.stop();
        } finally {
            fixture.close();
        }
    }

    private static void startupUnloadFailure() throws Exception {
        Fixture fixture = new Fixture("startup-fail");
        try {
            fixture.model.failUnload = true;
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Exception error = expectDay29(() -> service.start(session.id()));
            require(error.getMessage().contains("выгрузить"),
                    "ошибка старта без причины выгрузки: " + error.getMessage());
            require(!service.active(), "active после сбоя выгрузки");
            require("failed".equals(service.status().status()),
                    "status после сбоя выгрузки: " + service.status().status());
        } finally {
            fixture.close();
        }
    }

    private static void invalidAnswer() throws Exception {
        Fixture fixture = new Fixture("invalid");
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            fixture.model.invalidQuestion = 1;
            Day29Service.StartResponse start = service.start(session.id());
            RecordingSink sink = new RecordingSink();
            service.answerTurn(session.id(), start.plan().get(0).questionText(), sink,
                    event -> {
                    });
            Object payload = sink.last("rag_evidence");
            RagAnswer evidence = payload instanceof RagAnswer value ? value : null;
            require(evidence != null, "invalid rag_evidence не RagAnswer: " + payload);
            require(evidence.sources().isEmpty(), "invalid sources не пусты");
            require(evidence.quotes().isEmpty(), "invalid quotes не пусты");
            require(!evidence.sourcesPresent() && !evidence.quotesPresent(),
                    "invalid sourcesPresent/quotesPresent");
            require(!evidence.parseError().isBlank(),
                    "invalid без parseError");
            require(evidence.parseError().contains("JSON")
                            || evidence.parseError().contains("json"),
                    "invalid parseError: " + evidence.parseError());
            require(evidence.answer().equals("Модель не вернула разборчивый ответ."),
                    "invalid answer: " + evidence.answer());
            Object finalPayload = sink.last("final");
            Map<?, ?> finalMap = finalPayload instanceof Map<?, ?> value
                    ? value : null;
            require(finalMap != null, "invalid final не Map: " + finalPayload);
            String finalContent = String.valueOf(finalMap.get("content"));
            require(!finalContent.contains("Источники:")
                            && !finalContent.contains("Цитаты:"),
                    "invalid final со служебными заголовками: " + finalContent);
            require(finalContent.equals("Модель не вернула разборчивый ответ."),
                    "invalid final: " + finalContent);

            Day29Report report = new Day29ReportStore().load(fixture.fullPath());
            require(report.results().size() == 1, "invalid results: "
                    + report.results().size());
            Day29Result result = report.results().get(0);
            require(!result.valid(), "invalid result.valid");
            require(!result.correct(), "invalid result.correct");
            require(!result.errors().isEmpty(), "invalid result.errors пуст");
            require(result.error() == null, "invalid result.error: " + result.error());
        } finally {
            fixture.close();
        }
    }

    private static void contentOnlyAnswer() throws Exception {
        Fixture fixture = new Fixture("content");
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            fixture.model.contentOnlyQuestion = 1;
            Day29Service.StartResponse start = service.start(session.id());
            service.answerTurn(session.id(), start.plan().get(0).questionText(),
                    new RecordingSink(), event -> {
                    });
            Day29Report report = new Day29ReportStore().load(fixture.fullPath());
            Day29Result result = report.results().get(0);
            require(!result.valid(), "content-only valid: " + result.valid());
            require(!result.correct(), "content-only strict correct");
            require(!result.errors().isEmpty(), "content-only errors пуст");
            require(result.contentCorrect(), "content-only contentCorrect");
            Day29Report.Summary summary = report.summaryFor("v1");
            require(summary != null, "content-only summary");
            require(summary.correct() == 0, "content-only summary.correct: "
                    + summary.correct());
            require(summary.contentCorrect() == 1,
                    "content-only summary.contentCorrect: "
                            + summary.contentCorrect());
        } finally {
            fixture.close();
        }
    }

    private static void emptyRagContext() throws Exception {
        Fixture fixture = new Fixture("empty-context");
        try {
            fixture.retriever.empty = true;
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Service.StartResponse start = service.start(session.id());
            RecordingSink sink = new RecordingSink();
            service.answerTurn(session.id(), start.plan().get(0).questionText(), sink,
                    event -> {
                    });
            Map<?, ?> rag = asMap(sink.last("rag_context"), "empty rag_context");
            require("vector".equals(rag.get("mode")),
                    "empty rag_context.mode: " + rag.get("mode"));
            require(((Number) rag.get("threshold")).doubleValue() == 0.0,
                    "empty rag_context.threshold: " + rag.get("threshold"));
            Map<?, ?> stats = asMap(rag.get("stats"), "empty rag_context.stats");
            require(((Number) stats.get("context")).intValue() == 0,
                    "empty rag_context.stats.context: " + stats);
            require(((Number) stats.get("vectorFound")).intValue() == 0,
                    "empty rag_context.stats.vectorFound: " + stats);
            require(((Number) stats.get("fused")).intValue() == 0,
                    "empty rag_context.stats.fused: " + stats);
            require(((List<?>) rag.get("chunks")).isEmpty(),
                    "empty rag_context.chunks: " + rag.get("chunks"));
        } finally {
            fixture.close();
        }
    }

    private static void ragContextTruncation() throws Exception {
        Fixture fixture = new Fixture("rag-truncation");
        try {
            fixture.retriever.chunkCount = 5;
            fixture.retriever.chunkChars = 810;
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Service.StartResponse start = service.start(session.id());
            RecordingSink sink = new RecordingSink();
            // v1..v3 по 10 вопросов + v4/q1 = 31 ход.
            for (int index = 0; index < 31; index++) {
                service.answerTurn(session.id(), start.plan().get(index).questionText(),
                        sink, event -> {
                        });
            }
            Map<?, ?> v4 = asMap(sink.last("rag_context"), "v4 rag_context");
            Map<?, ?> v4Stats = asMap(v4.get("stats"), "v4 stats");
            require(((Number) v4Stats.get("vectorFound")).intValue() == 5,
                    "v4 vectorFound: " + v4Stats);
            require(((Number) v4Stats.get("context")).intValue() == 4,
                    "v4 context: " + v4Stats);
            require(((Number) v4Stats.get("vectorDropped")).intValue() == 1,
                    "v4 vectorDropped: " + v4Stats);
            require(((List<?>) v4.get("chunks")).size() == 4,
                    "v4 chunks: " + ((List<?>) v4.get("chunks")).size());

            // v4/q2..q10 + v5/q1 = ещё 10 ходов.
            for (int index = 31; index < 41; index++) {
                service.answerTurn(session.id(), start.plan().get(index).questionText(),
                        sink, event -> {
                        });
            }
            Map<?, ?> v5 = asMap(sink.last("rag_context"), "v5 rag_context");
            Map<?, ?> v5Stats = asMap(v5.get("stats"), "v5 stats");
            require(((Number) v5Stats.get("vectorFound")).intValue() == 5,
                    "v5 vectorFound: " + v5Stats);
            require(((Number) v5Stats.get("context")).intValue() == 0,
                    "v5 context: " + v5Stats);
            require(((Number) v5Stats.get("vectorDropped")).intValue() == 5,
                    "v5 vectorDropped: " + v5Stats);
            require(((List<?>) v5.get("chunks")).isEmpty(),
                    "v5 chunks: " + v5.get("chunks"));
            service.stop();
        } finally {
            fixture.close();
        }
    }

    private static void ramIsolation() throws Exception {
        Fixture fixture = new Fixture("ram");
        try {
            long high = 11L * 1024 * 1024 * 1024;
            long low = 3L * 1024 * 1024 * 1024;
            fixture.models.vramOverrides = Map.of("model-1", high, "model-2", low);
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Service.StartResponse start = service.start(session.id());
            for (int index = 0; index < 20; index++) {
                service.answerTurn(session.id(), start.plan().get(index).questionText(),
                        new RecordingSink(), event -> {
                        });
            }
            service.stop();
            Day29Report report = new Day29ReportStore().load(fixture.fullPath());
            Day29Report.Summary first = report.summaryFor("v1");
            Day29Report.Summary second = report.summaryFor("v2");
            require(first != null && second != null, "нет сводок RAM");
            require(first.ramBytesPeak() == high,
                    "v1 RAM: " + first.ramBytesPeak());
            require(second.ramBytesPeak() == low,
                    "v2 RAM унаследовала прошлый вариант: "
                            + second.ramBytesPeak());
            require(second.total() == 10, "v2 total: " + second.total());
            require(fixture.model.unloadCalls == 2, "RAM unload-вызовов: "
                    + fixture.model.unloadCalls);
            require(fixture.models.operations.get(0).startsWith("unload:original"),
                    "RAM: перед v1 нет выгрузки исходной модели: "
                            + fixture.models.operations);
            require(fixture.models.operations.get(1).startsWith("switch:model-1"),
                    "RAM: нет switch v1: " + fixture.models.operations);
            require(fixture.models.operations.get(2).startsWith("unload:model-1"),
                    "RAM: перед v2 нет выгрузки v1: "
                            + fixture.models.operations);
            require(fixture.models.operations.get(3).startsWith("switch:model-2"),
                    "RAM: нет switch v2: " + fixture.models.operations);
        } finally {
            fixture.close();
        }
    }

    private static void demoRun() throws Exception {
        Fixture fixture = new Fixture("demo");
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Service.StartResponse full = service.start(session.id());
            runAll(service, full, session.id(), new RecordingSink());
            String fullJson = Files.readString(fixture.fullPath(), StandardCharsets.UTF_8);
            String selectedJson = Files.readString(fixture.selectedPath(),
                    StandardCharsets.UTF_8);

            Day29Service demoService = fixture.service("demo");
            Day29Service.StartResponse demo = demoService.start(session.id());
            require(demo.plan().size() == 14, "demo план: " + demo.plan().size());
            require(demo.questionCount() == 2, "demo questionCount");
            RecordingSink sink = new RecordingSink();
            runAll(demoService, demo, session.id(), sink);
            require("completed".equals(demoService.status().status()), "demo status");
            Day29Report report = new Day29ReportStore().load(fixture.demoPath());
            require("demo".equals(report.scenario()), "demo.scenario");
            require(report.results().size() == 14, "demo results: "
                    + report.results().size());
            require(report.summary().size() == 7, "demo summary");
            require(report.recommendation() == null, "demo recommendation");
            require(report.memoryChoice() == null, "demo memoryChoice");
            require(Files.readString(fixture.selectedPath(), StandardCharsets.UTF_8)
                            .equals(selectedJson),
                    "demo перезаписал selected.json");
            require(Files.readString(fixture.fullPath(), StandardCharsets.UTF_8)
                            .equals(fullJson),
                    "demo тронул bench-full.json");
        } finally {
            fixture.close();
        }
    }

    private static void stopRun() throws Exception {
        Fixture fixture = new Fixture("stop");
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Service.StartResponse start = service.start(session.id());
            service.answerTurn(session.id(), start.plan().get(0).questionText(),
                    new RecordingSink(), event -> {
                    });
            service.answerTurn(session.id(), start.plan().get(1).questionText(),
                    new RecordingSink(), event -> {
                    });
            Day29Service.StopResponse stopped = service.stop();
            require("stopped".equals(stopped.status()), "stop.status: "
                    + stopped.status());
            require(!service.active(), "active после stop");
            require("stopped".equals(service.status().status()), "status после stop");
            Day29Report report = new Day29ReportStore().load(fixture.fullPath());
            require(Day29Report.STOPPED.equals(report.status()), "report stopped");
            require(report.results().size() == 2, "partial results: "
                    + report.results().size());
            require(report.recommendation() == null, "partial recommendation");
            expectConflict(service::stop);
        } finally {
            fixture.close();
        }
    }

    private static void modelFailure() throws Exception {
        Fixture fixture = new Fixture("failure");
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            fixture.model.failQuestion = 3;
            Day29Service.StartResponse start = service.start(session.id());
            service.answerTurn(session.id(), start.plan().get(0).questionText(),
                    new RecordingSink(), event -> {
                    });
            service.answerTurn(session.id(), start.plan().get(1).questionText(),
                    new RecordingSink(), event -> {
                    });
            Day29Exception error = expectDay29(() -> service.answerTurn(session.id(),
                    start.plan().get(2).questionText(), new RecordingSink(),
                    event -> {
                    }));
            require(Day29Exception.CODE_FAILED.equals(error.code()),
                    "код ошибки: " + error.code());
            require(!service.active(), "active после сбоя");
            require("failed".equals(service.status().status()), "status после сбоя");
            Day29Report report = new Day29ReportStore().load(fixture.fullPath());
            require(Day29Report.FAILED.equals(report.status()), "report failed");
            require(report.error() != null && report.error().contains("модель"),
                    "report.error: " + report.error());
            require(report.results().size() == 3, "results после сбоя: "
                    + report.results().size());
            Day29Report.Summary first = report.summaryFor("v1");
            require(first != null && first.failed(), "v1 должна быть failed");
            require(first.total() == 3, "v1 total: " + first.total());
            require(first.correct() == 2, "v1 correct: " + first.correct());
            require(!Files.exists(fixture.selectedPath()), "selected при сбое");
        } finally {
            fixture.close();
        }
    }

    private static void sequenceFailure() throws Exception {
        Fixture fixture = new Fixture("sequence");
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            service.start(session.id());
            Day29Exception error = expectDay29(() -> service.answerTurn(session.id(),
                    "чужой вопрос", new RecordingSink(), event -> {
                    }));
            require(Day29Exception.CODE_SEQUENCE.equals(error.code()),
                    "код: " + error.code());
            require(!service.active(), "active после sequence");
            require("stopped".equals(service.status().status()), "status sequence");
            Day29Report report = new Day29ReportStore().load(fixture.fullPath());
            require(Day29Report.STOPPED.equals(report.status()), "report sequence");
            require(report.error() != null && report.error().contains("порядок"),
                    "report.error: " + report.error());
        } finally {
            fixture.close();
        }
    }

    private static void cancellation() throws Exception {
        Fixture fixture = new Fixture("cancel");
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Service.StartResponse start = service.start(session.id());
            AtomicInteger deltas = new AtomicInteger();
            Consumer<AgentEvent> tracker = event -> {
                if (event instanceof AgentEvent.ModelDelta && deltas.incrementAndGet() == 1) {
                    throw new GenerationCancelledException("user");
                }
            };
            try {
                service.answerTurn(session.id(), start.plan().get(0).questionText(),
                        new RecordingSink(), tracker);
                throw new AssertionError("ожидалась отмена");
            } catch (GenerationCancelledException expected) {
                require("user".equals(expected.reason()), "reason: " + expected.reason());
            }
            require(!service.active(), "active после отмены");
            require("stopped".equals(service.status().status()), "status отмены");
            Day29Report report = new Day29ReportStore().load(fixture.fullPath());
            require(Day29Report.STOPPED.equals(report.status()), "report отмены");
            require(report.results().isEmpty(), "отмена не должна давать результат");
        } finally {
            fixture.close();
        }
    }

    private static void eventCancellation() throws Exception {
        Fixture fixture = new Fixture("cancel-event");
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Service.StartResponse start = service.start(session.id());
            RecordingSink sink = new RecordingSink();
            sink.failOn("rag_evidence");
            try {
                service.answerTurn(session.id(), start.plan().get(0).questionText(),
                        sink, event -> {
                        });
                throw new AssertionError("ожидалась отмена по событию");
            } catch (GenerationCancelledException expected) {
                require("client".equals(expected.reason()),
                        "reason: " + expected.reason());
            }
            require(!service.active(), "active после отмены события");
            require("stopped".equals(service.status().status()),
                    "status отмены события");
            Day29Report report = new Day29ReportStore().load(fixture.fullPath());
            require(Day29Report.STOPPED.equals(report.status()), "report события");
            require(report.results().isEmpty(), "результат при отмене события");
        } finally {
            fixture.close();
        }
    }

    private static void warmFailure() throws Exception {
        Fixture fixture = new Fixture("warm");
        try {
            fixture.models.failModel = "model-2";
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Service.StartResponse start = service.start(session.id());
            for (int index = 0; index < 10; index++) {
                service.answerTurn(session.id(), start.plan().get(index).questionText(),
                        new RecordingSink(), event -> {
                        });
            }
            Day29Exception error = expectDay29(() -> service.answerTurn(session.id(),
                    start.plan().get(10).questionText(), new RecordingSink(),
                    event -> {
                    }));
            require(Day29Exception.CODE_FAILED.equals(error.code()),
                    "код warm: " + error.code());
            Day29Report report = new Day29ReportStore().load(fixture.fullPath());
            require(Day29Report.FAILED.equals(report.status()), "report warm failed");
            Day29Report.Summary second = report.summaryFor("v2");
            require(second != null && second.failed(), "v2 должна быть failed");
            require(second.total() == 0, "v2 total: " + second.total());
            require(report.results().size() == 10, "results warm: "
                    + report.results().size());
        } finally {
            fixture.close();
        }
    }

    private static void missingModel() throws Exception {
        Fixture fixture = new Fixture("missing") {
            @Override
            List<String> installedNames() {
                List<String> names = new ArrayList<>(super.installedNames());
                names.remove("model-4");
                return names;
            }
        };
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Exception error = expectDay29(() -> service.start(session.id()));
            require(error.getMessage().contains("Не установлены"),
                    "missing model: " + error.getMessage());
            require(!service.active(), "active при missing model");
        } finally {
            fixture.close();
        }
    }

    private static void chatControllerIntegration() throws Exception {
        Fixture fixture = new Fixture("chat");
        ExecutorService executor = TurnTestSupport.executor();
        ScheduledExecutorService scheduler = TurnTestSupport.scheduler();
        try {
            AgentSession session = fixture.session("s1");
            Day29Service service = fixture.service();
            Day29Service.StartResponse start = service.start(session.id());
            GenerationRegistry registry = new GenerationRegistry();
            List<TurnTestSupport.RecordingEmitter> created = new ArrayList<>();
            ChatController controller = new ChatController(fixture.agentService, null,
                    fixture.store, null, null, fixture.model, new GenerationTracker(),
                    registry, null, executor, scheduler, JSON, service) {
                @Override
                SseEmitter newEmitter() {
                    TurnTestSupport.RecordingEmitter emitter =
                            new TurnTestSupport.RecordingEmitter();
                    created.add(emitter);
                    return emitter;
                }
            };
            controller.phaseTickMs(20);
            controller.send(session.id(), new ChatController.MessageRequest(
                    start.plan().get(0).questionText(), false, "full", "structural",
                    "req-1"));
            require(created.size() == 1, "эмиттер не создан");
            TurnTestSupport.RecordingEmitter first = created.get(0);
            TurnTestSupport.await("первый ход Дня 29", () ->
                    !TurnTestSupport.eventBlocks(first, "final").isEmpty());
            require(!TurnTestSupport.eventBlocks(first, "turn_started").isEmpty(),
                    "нет turn_started");
            require(!TurnTestSupport.eventBlocks(first, "rag_context").isEmpty(),
                    "нет rag_context");
            require(!TurnTestSupport.eventBlocks(first, "rag_evidence").isEmpty(),
                    "нет rag_evidence");
            require(!TurnTestSupport.eventBlocks(first, "model_delta").isEmpty(),
                    "нет model_delta");
            require(!TurnTestSupport.eventBlocks(first, "usage").isEmpty(),
                    "нет usage");
            String finalBlock = TurnTestSupport.eventBlocks(first, "final").get(0);
            require(finalBlock.contains("факт-1-1"), "final без очищенного ответа: "
                    + finalBlock);

            controller.send(session.id(), new ChatController.MessageRequest(
                    "чужой вопрос", false, "full", "structural", "req-2"));
            require(created.size() == 2, "второй эмиттер не создан");
            TurnTestSupport.RecordingEmitter second = created.get(1);
            TurnTestSupport.await("agent_error DAY29_SEQUENCE", () ->
                    !TurnTestSupport.eventBlocks(second, "agent_error").isEmpty());
            String errorBlock = TurnTestSupport.eventBlocks(second, "agent_error").get(0);
            require(errorBlock.contains("DAY29_SEQUENCE"),
                    "agent_error без кода: " + errorBlock);
            require(!service.active(), "active после sequence через контроллер");
        } finally {
            executor.shutdownNow();
            scheduler.shutdownNow();
            fixture.close();
        }
    }

    private static void runAll(Day29Service service, Day29Service.StartResponse start,
                               String sessionId, RecordingSink sink) {
        for (Day29Service.PlanEntry entry : start.plan()) {
            service.answerTurn(sessionId, entry.questionText(), sink, event -> {
            });
        }
    }

    private static Day29Exception expectDay29(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидалась Day29Exception");
        } catch (Day29Exception e) {
            return e;
        }
    }

    private static void expectConflict(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидался конфликт");
        } catch (Day29Exception e) {
            require(e.conflict(), "ожидался conflict: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value, String what) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new AssertionError(what + " не Map: " + value);
        }
        return (Map<String, Object>) map;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    /** Сборка одного сценария: временные конфиги, фейки, сервис. */
    private static class Fixture implements AutoCloseable {
        private final Path root;
        private final InMemoryConversationStore store = new InMemoryConversationStore();
        private final FakeSwitch models;
        private final FakeModel model;
        private final Day29Config config;
        private final RagRuntime runtime;
        private final FakeRetriever retriever;
        private final Day29MemoryProbe probe;
        private final AgentService agentService;
        private final Day29ReportStore reports;
        private final Day29Service service;

        private Fixture(String name) throws Exception {
            this.root = Files.createTempDirectory("day29-service-" + name);
            Path questions = writeQuestions();
            Path configFile = writeConfig(questions);
            this.config = new Day29ConfigLoader().load(configFile);
            require(config.usable(), "конфиг: " + config.problem());
            Path ragFile = writeRagConfig(questions);
            RagConfig ragConfig = new RagConfigLoader().load(ragFile);
            require(ragConfig.usable(), "rag: " + ragConfig.problem());
            FakeDocumentIndexStore indexStore = new FakeDocumentIndexStore(questions);
            FakeVectorIndex vectorIndex = new FakeVectorIndex();
            RagService ragService = new RagService(new FakeEmbeddings(), vectorIndex,
                    "huginn_structural", 5);
            this.runtime = new RagRuntime(ragConfig, ragService, null, null, null,
                    indexStore, vectorIndex);
            this.models = new FakeSwitch(installedNames());
            this.model = new FakeModel(models);
            this.agentService = new AgentService(store, null, model, null, null,
                    null, null);
            this.probe = new Day29MemoryProbe(models);
            this.reports = new Day29ReportStore();
            this.retriever = new FakeRetriever();
            this.service = new TestService(config, runtime, retriever, model, models,
                    probe, store, agentService, reports, "full");
        }

        List<String> installedNames() {
            return List.of("model-1", "model-2", "model-3", "model-4", "model-5",
                    "model-6", "model-7");
        }

        AgentSession session(String id) {
            Instant now = Instant.now();
            AgentSession session = new AgentSession(id, "Новый чат", Mode.LOCAL,
                    "original:model", "full", List.of(), Map.of(), null, 0,
                    AgentLimits.defaults(), now, now);
            return store.create(session);
        }

        Day29Service service() {
            return service;
        }

        Day29Service service(String scenario) {
            return new TestService(config, runtime, retriever, model, models, probe,
                    store, agentService, reports, scenario);
        }

        Path fullPath() {
            return root.resolve("out/bench-full.json");
        }

        Path demoPath() {
            return root.resolve("out/bench-demo.json");
        }

        Path selectedPath() {
            return root.resolve("out/selected.json");
        }

        private Path writeQuestions() throws Exception {
            ObjectNode node = JSON.createObjectNode();
            node.put("version", 1);
            ArrayNode questions = node.putArray("questions");
            for (int index = 1; index <= 10; index++) {
                ObjectNode item = questions.addObject();
                item.put("id", "q" + index);
                item.put("question", "Вопрос " + index + "?");
                item.put("source", SOURCE);
                item.put("anchor", "якорь-" + index);
                item.put("expected", "факт-" + index);
                ArrayNode facts = item.putArray("facts");
                facts.addArray().add("факт-" + index + "-1");
                facts.addArray().add("факт-" + index + "-2");
            }
            Path file = root.resolve("questions.json");
            Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(node), StandardCharsets.UTF_8);
            return file;
        }

        private Path writeConfig(Path questions) throws Exception {
            ObjectNode node = JSON.createObjectNode();
            node.put("version", 1);
            node.put("enabled", true);
            node.put("questionsPath", questions.toString());
            node.put("defaultScenario", "full");
            node.put("topK", 5);
            node.put("maxOutputTokens", 400);
            node.put("keepAlive", "10m");
            node.put("memoryBudgetBytes", 12884901888L);
            ObjectNode scenarios = node.putObject("scenarios");
            ObjectNode full = scenarios.putObject("full");
            full.putNull("questionIds");
            full.put("resultsPath", fullPath().toString());
            full.put("selectedPath", selectedPath().toString());
            ObjectNode demo = scenarios.putObject("demo");
            demo.putArray("questionIds").add("q1").add("q2");
            demo.put("resultsPath", demoPath().toString());
            Day29Config realConfig = new Day29ConfigLoader()
                    .load(Path.of("config/day29/rag-bench.json"));
            require(realConfig.configured(), "реальный конфиг шаблонов: "
                    + realConfig.problem());
            ObjectNode templates = node.putObject("templates");
            for (String id : List.of("t1", "t2", "t3")) {
                var template = realConfig.template(id);
                require(template != null, "реальный шаблон " + id);
                templates.putObject(id).put("name", template.name())
                        .put("instructions", template.instructions());
            }
            int[] contexts = {8192, 8192, 8192, 2048, 1024, 8192, 8192};
            String[] templatesIds = {"t1", "t1", "t1", "t1", "t1", "t2", "t3"};
            ArrayNode variants = node.putArray("variants");
            for (int index = 0; index < 7; index++) {
                ObjectNode variant = variants.addObject();
                variant.put("id", "v" + (index + 1));
                variant.put("label", "Вариант " + (index + 1));
                variant.put("model", "model-" + (index + 1));
                variant.put("quantization", index % 2 == 0 ? "nvfp4" : "mxfp8");
                variant.put("numCtx", contexts[index]);
                variant.put("template", templatesIds[index]);
            }
            Path file = root.resolve("rag-bench.json");
            Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(node), StandardCharsets.UTF_8);
            return file;
        }

        private Path writeRagConfig(Path questions) throws Exception {
            ObjectNode node = JSON.createObjectNode();
            node.put("version", 1);
            node.put("enabled", true);
            node.put("qdrantUrl", "http://127.0.0.1:6333");
            node.put("ollamaUrl", "http://127.0.0.1:11434");
            node.put("embeddingModel", "bge-m3");
            node.put("strategy", "structural");
            node.put("collection", "huginn_structural");
            node.put("fixedCollection", "huginn_fixed");
            node.put("topK", 5);
            node.put("retrieveTopK", 20);
            node.put("scoreThreshold", 0.5);
            node.put("rrfK", 60);
            node.put("vectorWeight", 1.0);
            node.put("lexicalWeight", 0.9);
            node.put("rewriteTimeoutSeconds", 10);
            node.put("rewriteMaxTokens", 60);
            node.put("indexDb", root.resolve("index.db").toString());
            node.put("evalQuestions", questions.toString());
            node.put("evalResults", root.resolve("legacy.json").toString());
            Path file = root.resolve("rag.json");
            Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(node), StandardCharsets.UTF_8);
            return file;
        }

        @Override
        public void close() throws Exception {
            if (!Files.exists(root)) {
                return;
            }
            try (Stream<Path> stream = Files.walk(root)) {
                for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static final class TestService extends Day29Service {
        private TestService(Day29Config config, RagRuntime runtime,
                            RagControlRetriever retriever, ModelPort model,
                            Day29ModelSwitch models, Day29MemoryProbe memory,
                            InMemoryConversationStore store, AgentService agentService,
                            Day29ReportStore reports, String scenario) {
            super(config, runtime, retriever, model, models, memory, store,
                    agentService, reports, scenario);
        }

        @Override
        protected String availabilityProblem() {
            return null;
        }
    }

    private static final class RecordingSink implements EventSink {
        private final Map<String, Integer> counts = new LinkedHashMap<>();
        private final List<Sent> events = new ArrayList<>();
        private String failOn;

        void failOn(String name) {
            this.failOn = name;
        }

        @Override
        public void send(String name, Object payload) throws IOException {
            if (name.equals(failOn)) {
                throw new IOException("клиент отключился");
            }
            counts.merge(name, 1, Integer::sum);
            events.add(new Sent(name, payload));
        }

        int count(String name) {
            return counts.getOrDefault(name, 0);
        }

        Object last(String name) {
            for (int index = events.size() - 1; index >= 0; index--) {
                if (events.get(index).name().equals(name)) {
                    return events.get(index).payload();
                }
            }
            return null;
        }

        private record Sent(String name, Object payload) {
        }
    }

    private static final class FakeSwitch implements Day29ModelSwitch {
        private final List<String> installed;
        private final List<String> switches = new ArrayList<>();
        private final List<String> operations = new ArrayList<>();
        private boolean running = true;
        private String current = "original:model";
        private int numCtx = 4096;
        private String keepAlive = "30m";
        private String failModel;
        private Map<String, Long> vramOverrides = Map.of();

        private FakeSwitch(List<String> installed) {
            this.installed = List.copyOf(installed);
        }

        @Override
        public List<ModelSwitchService.LocalModel> listLocalModels() {
            List<ModelSwitchService.LocalModel> models = new ArrayList<>();
            for (String name : installed) {
                boolean loaded = name.equals(current) && running;
                models.add(new ModelSwitchService.LocalModel(name, sizeFor(name),
                        loaded, loaded ? vramFor(name) : 0));
            }
            return models;
        }

        @Override
        public List<ModelSwitchService.LocalModel> runningModels() {
            if (current == null || !running) {
                return List.of();
            }
            return List.of(new ModelSwitchService.LocalModel(current, sizeFor(current),
                    true, vramFor(current)));
        }

        @Override
        public ModelSwitchService.SwitchResult switchTo(String model, Integer numCtx,
                                                        String keepAlive) {
            switches.add(model + "@" + numCtx);
            operations.add("switch:" + model + "@" + numCtx);
            if (model.equals(failModel)) {
                throw new IllegalStateException("switch failed: " + model);
            }
            this.current = model;
            this.running = true;
            this.numCtx = numCtx == null ? 4096 : numCtx;
            this.keepAlive = keepAlive == null ? "30m" : keepAlive;
            return new ModelSwitchService.SwitchResult(model, "ollama", this.numCtx,
                    this.keepAlive, 100, null);
        }

        @Override
        public String currentModel() {
            return current;
        }

        @Override
        public int currentNumCtx() {
            return numCtx;
        }

        @Override
        public String currentKeepAlive() {
            return keepAlive;
        }

        private void markUnloaded() {
            operations.add("unload:" + current);
            running = false;
        }

        private long vramFor(String model) {
            Long override = vramOverrides.get(model);
            if (override != null) {
                return override;
            }
            int index = number(model);
            return index <= 0 ? 500_000_000L : 1_000_000_000L * index;
        }

        private long sizeFor(String model) {
            return vramFor(model) + 100_000_000L;
        }

        private static int number(String model) {
            int dash = model == null ? -1 : model.lastIndexOf('-');
            if (dash < 0 || dash == model.length() - 1) {
                return 0;
            }
            try {
                return Integer.parseInt(model.substring(dash + 1));
            } catch (NumberFormatException e) {
                return 0;
            }
        }
    }

    private static final class FakeModel implements ModelPort {
        private final FakeSwitch models;
        private int warmCalls;
        private int realCalls;
        private int unloadCalls;
        private final List<ChatCommand> unloadCommands = new ArrayList<>();
        private boolean failUnload;
        private Integer failQuestion;
        private Integer invalidQuestion;
        private Integer contentOnlyQuestion;

        private FakeModel(FakeSwitch models) {
            this.models = models;
        }

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake-day29", "ollama", "fake", Mode.LOCAL,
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
            if ("day29-unload".equals(command.purpose())) {
                unloadCalls++;
                unloadCommands.add(command);
                if (failUnload) {
                    throw new IllegalStateException("unload boom");
                }
                models.markUnloaded();
                return new ChatResult("", List.of(), "stop",
                        new Usage(0, 0, null, 1L));
            }
            if ("day29-warmup".equals(command.purpose())) {
                warmCalls++;
                return new ChatResult("ok", List.of(), "stop",
                        new Usage(1, 1, null, 1L));
            }
            realCalls++;
            int number = number(command);
            if (failQuestion != null && number == failQuestion) {
                events.accept(new AgentEvent.ModelDelta("{"));
                throw new IllegalStateException("boom");
            }
            String reply = invalidQuestion != null && number == invalidQuestion
                    ? "не json"
                    : contentOnlyQuestion != null && number == contentOnlyQuestion
                    ? contentOnlyAnswer(number) : answer(number);
            events.accept(new AgentEvent.ModelDelta(reply));
            ModelMetrics metrics = new ModelMetrics(0, 0, 1000, 1100, 5, 100, 20,
                    command.options() == null || command.options().numCtx() == null
                            ? 8192 : command.options().numCtx(),
                    models.currentModel(), "10m", 1_000_000_000L);
            Usage usage = new Usage(100, 20, null, 1100L, metrics);
            events.accept(new AgentEvent.UsageUpdated(usage));
            return new ChatResult(reply, List.of(), "stop", usage, metrics);
        }

        private static int number(ChatCommand command) {
            for (AgentMessage message : command.messages()) {
                if (message.role() != Role.USER) {
                    continue;
                }
                String text = message.content() == null ? "" : message.content();
                StringBuilder digits = new StringBuilder();
                for (int index = 0; index < text.length(); index++) {
                    char symbol = text.charAt(index);
                    if (Character.isDigit(symbol)) {
                        digits.append(symbol);
                    }
                }
                if (!digits.isEmpty()) {
                    return Integer.parseInt(digits.toString());
                }
            }
            return 1;
        }

        private static String contentOnlyAnswer(int number) {
            ObjectNode root = JSON.createObjectNode();
            root.put("answer", "факт-" + number + "-1 и факт-" + number + "-2");
            root.put("refused", false);
            root.putArray("sources");
            root.putArray("citations");
            return root.toString();
        }

        private static String answer(int number) {
            ObjectNode root = JSON.createObjectNode();
            root.put("answer", "факт-" + number + "-1 и факт-" + number + "-2");
            root.put("refused", false);
            ObjectNode source = root.putArray("sources").addObject();
            source.put("n", 1);
            source.put("source", SOURCE);
            source.put("section", "Раздел " + number);
            source.put("chunkId", "c" + number);
            ObjectNode citation = root.putArray("citations").addObject();
            citation.put("n", 1);
            citation.put("quote", "факт-" + number + "-1");
            return root.toString();
        }
    }

    private static final class FakeRetriever implements RagControlRetriever {
        private String question = "";
        private boolean empty;
        private int chunkCount = 1;
        private int chunkChars;

        @Override
        public float[] embed(String question) {
            this.question = question;
            return new float[]{0.1f, 0.2f};
        }

        @Override
        public List<ScoredChunk> search(float[] vector, String collection, int limit) {
            if (empty) {
                return List.of();
            }
            int number = questionNumber(question);
            String facts = "якорь-" + number + ". факт-" + number + "-1 и факт-"
                    + number + "-2.";
            List<ScoredChunk> result = new ArrayList<>();
            int count = Math.max(1, chunkCount);
            for (int index = 1; index <= count; index++) {
                String padding = chunkChars <= 0 ? ""
                        : "слово ".repeat(Math.max(0, (chunkChars - facts.length()) / 6));
                String text = index == 1 ? facts + (padding.isEmpty() ? "" : " " + padding)
                        : padding;
                String chunkId = index == 1 ? "c" + number : "x" + index;
                result.add(new ScoredChunk(chunkId, "structural", SOURCE, "book",
                        "Раздел " + number, text, 0.9 - index * 0.01));
            }
            return result;
        }

        private static int questionNumber(String question) {
            StringBuilder digits = new StringBuilder();
            for (int index = 0; index < question.length(); index++) {
                char symbol = question.charAt(index);
                if (Character.isDigit(symbol)) {
                    digits.append(symbol);
                }
            }
            return digits.isEmpty() ? 1 : Integer.parseInt(digits.toString());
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

    private static final class FakeDocumentIndexStore implements DocumentIndexStore {
        private final Path questions;

        private FakeDocumentIndexStore(Path questions) {
            this.questions = questions;
        }

        @Override
        public void replaceStrategy(String strategy, List<IndexedChunk> chunks,
                                    List<float[]> vectors, String model, int dim) {
            throw new UnsupportedOperationException("тест не пишет в индекс");
        }

        @Override
        public List<IndexedChunk> readChunks(String strategy) {
            return List.of();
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
            return false;
        }
    }
}
