package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.InMemoryConversationStore;
import ru.pyshkov.huginn.agent.hybrid.CloudGateway;
import ru.pyshkov.huginn.agent.hybrid.HybridConfig;
import ru.pyshkov.huginn.agent.hybrid.HybridReport;
import ru.pyshkov.huginn.agent.hybrid.HybridReportStore;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Pricing;
import ru.pyshkov.huginn.core.Usage;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** Самотест сервиса гибридного прогона Дня 30 на фейках. */
public final class HybridServiceSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("day30-service");
        try {
            fullRun(root);
            usdRubFromConfig(root);
            warmUpFailure(root);
        } finally {
            deleteRecursively(root);
        }
        System.out.println("HybridServiceSelfTest OK");
    }

    /** Курс из конфигурации попадает в расчёт стоимости и в отчёт. */
    private static void usdRubFromConfig(Path root) throws Exception {
        Path queries = writeQueries(root);
        Path report = root.resolve("out/hybrid-rate.json");
        HybridConfig config = config(queries, report);
        Fixture fixture = new Fixture(config, report, null, 100.0);
        HybridService service = fixture.service;
        HybridService.StartResponse start = service.start(fixture.session.id());
        // simple-1: локальный ответ не проходит проверку и уходит в облако.
        service.answerTurn(fixture.session.id(), start.queries().get(0).text(),
                new RecordingSink());
        HybridService.Status status = service.status();
        require(Math.abs(status.counters().actualCloudRub() - 0.0006) < 1e-9,
                "actualCloudRub при курсе 100: "
                        + status.counters().actualCloudRub());
        HybridReport stored = new HybridReportStore().load(report);
        require(Math.abs(stored.usdRub() - 100.0) < 1e-9,
                "report.usdRub: " + stored.usdRub());
        service.stop();
    }

    /** Провал прогрева: прогон не начинается, отчёт не пишется. */
    private static void warmUpFailure(Path root) throws Exception {
        Path queries = writeQueries(root);
        Path report = root.resolve("out/hybrid-warmup-failed.json");
        HybridConfig config = config(queries, report);
        Fixture fixture = new Fixture(config, report, "локальная модель упала");
        expectHybrid(() -> fixture.service.start(fixture.session.id()),
                "Локальная модель недоступна");
        require(!fixture.service.active(),
                "режим включился при недоступной локальной модели");
        require(!Files.exists(report),
                "отчёт записан при провале прогрева: " + report);
        require(fixture.saved.isEmpty(), "ходы сохранены при провале прогрева");
    }

    private static void fullRun(Path root) throws Exception {
        Path queries = writeQueries(root);
        Path report = root.resolve("out/hybrid-run.json");
        HybridConfig config = config(queries, report);
        Fixture fixture = new Fixture(config, report);
        HybridService service = fixture.service;
        String sessionId = fixture.session.id();

        HybridService.Status idle = service.status();
        require(idle.enabled(), "idle.enabled");
        require(!idle.running() && !idle.completed(), "idle running/completed");
        require(idle.total() == 0 && idle.index() == 0, "idle прогресс");
        require("none".equals(idle.keySource()), "keySource: " + idle.keySource());
        require(!idle.keyInClient(), "keyInClient idle");
        require("server".equals(idle.proxy()), "proxy: " + idle.proxy());
        require("qwen3.5:9b-mlx".equals(idle.localModel()), "localModel");
        require("deepseek-flash".equals(idle.cloudModel()), "cloudModel");
        require(!service.active(), "active до старта");

        expectHybrid(() -> service.start("нет-такой-сессии"), "не найдена");

        HybridService.StartResponse start = service.start(sessionId);
        require(start.total() == 20, "start.total: " + start.total());
        require(start.queries().size() == 20, "start.queries: "
                + start.queries().size());
        require("simple-1".equals(start.queries().get(0).id()), "план[0]");
        require("private-1".equals(start.queries().get(16).id()),
                "план[16]: " + start.queries().get(16).id());
        require(service.active(), "active после старта");
        require(service.status().running(), "status.running");
        require(!fixture.local.commands.isEmpty()
                        && "hybrid-warmup".equals(
                                fixture.local.commands.get(0).purpose()),
                "первый локальный вызов — не прогрев: "
                        + fixture.local.purposes());
        require(fixture.local.commands.get(0).maxTokens() == 8,
                "прогрев с maxTokens: " + fixture.local.commands.get(0).maxTokens());
        expectConflict(() -> service.start(sessionId));

        for (int index = 0; index < start.queries().size(); index++) {
            HybridService.PlanEntry entry = start.queries().get(index);
            RecordingSink sink = new RecordingSink();
            service.answerTurn(sessionId, entry.text(), sink);
            require(sink.count("hybrid_route") == 1,
                    "hybrid_route #" + index + ": " + sink.count("hybrid_route"));
            require(sink.count("final") == 1, "final #" + index);
            Map<?, ?> finalPayload = asMap(sink.last("final"), "final");
            require(!String.valueOf(finalPayload.get("content")).isBlank(),
                    "final без ответа");
            Map<?, ?> route = asMap(sink.last("hybrid_route"), "hybrid_route");
            require(route.get("queryId").equals(entry.id()),
                    "route.queryId: " + route.get("queryId"));
            require(route.get("offline").equals(false), "route.offline");
            require(route.containsKey("detail") && route.containsKey("costRub")
                            && route.containsKey("latencyMs")
                            && route.containsKey("cloudAvailable"),
                    "в hybrid_route не все поля: " + route.keySet());
            if (index == 0) {
                require("CLOUD".equals(route.get("route")), "route[0]: "
                        + route.get("route"));
                require("MISSING_FACTS".equals(route.get("reason")),
                        "reason[0]: " + route.get("reason"));
                require(route.get("localAttempt").equals(true), "localAttempt[0]");
                require(route.get("localValid").equals(false), "localValid[0]");
            } else if (index == 1) {
                require("LOCAL".equals(route.get("route")), "route[1]");
                require("LOCAL_FIRST".equals(route.get("reason")), "reason[1]");
                require(route.get("localValid").equals(true), "localValid[1]");
                require(((Number) route.get("costRub")).doubleValue() == 0.0,
                        "стоимость локального хода");
            } else if (index == 16) {
                require("LOCAL".equals(route.get("route")), "route private");
                require("PRIVATE".equals(route.get("reason")),
                        "reason private: " + route.get("reason"));
                require(route.get("localValid").equals(true), "localValid private");
            }
        }

        HybridService.Status done = service.status();
        require(!done.running(), "running после финиша");
        require(done.completed(), "completed после финиша");
        require(done.index() == 20 && done.total() == 20, "прогресс: "
                + done.index() + "/" + done.total());
        require(done.counters().local() == 19, "local: " + done.counters().local());
        require(done.counters().cloud() == 1, "cloud: " + done.counters().cloud());
        require(done.counters().privateLocal() == 4,
                "privateLocal: " + done.counters().privateLocal());
        require(done.counters().longContext() == 0,
                "longContext: " + done.counters().longContext());
        require(done.counters().fallbacks() == 1,
                "fallbacks: " + done.counters().fallbacks());
        require(Math.abs(done.counters().actualCloudRub() - 0.0005) < 1e-9,
                "actualCloudRub при курсе 82,14: "
                        + done.counters().actualCloudRub());
        require(done.counters().allCloudRub() > done.counters().actualCloudRub(),
                "allCloudRub <= actualCloudRub");
        require(done.counters().savedRub() > 0.0, "savedRub");
        require(done.counters().keptChars() > 0, "keptChars");
        require(done.counters().keptPromptTokens() > 0, "keptPromptTokens");
        require(done.counters().keptAnswerTokens() == 19,
                "keptAnswerTokens: " + done.counters().keptAnswerTokens());
        require(done.counters().localSharePercent() == 95.0,
                "localSharePercent: " + done.counters().localSharePercent());
        require(done.lastRoute() != null && "LOCAL".equals(done.lastRoute().route())
                        && "PRIVATE".equals(done.lastRoute().reason()),
                "lastRoute: " + done.lastRoute());
        require(service.active(), "режим выключился после прогона");

        String statusJson = JSON.writeValueAsString(done);
        for (String field : List.of("enabled", "running", "completed", "scenario",
                "index", "total", "localModel", "cloudModel", "cloudAvailable",
                "cloudReason", "offlineSimulated", "keySource", "keyInClient",
                "proxy", "counters", "lastRoute", "actualCloudRub", "allCloudRub",
                "savedRub", "keptChars", "localSharePercent")) {
            require(statusJson.contains("\"" + field + "\""),
                    "в статусе нет поля " + field + ": " + statusJson);
        }
        require(!statusJson.contains("test-key-not-a-secret"),
                "ключ попал в статус: " + statusJson);
        String startJson = JSON.writeValueAsString(start);
        require(startJson.contains("\"scenario\"") && startJson.contains("\"total\"")
                        && startJson.contains("\"queries\"")
                        && startJson.contains("\"category\"")
                        && startJson.contains("\"text\""),
                "ответ start: " + startJson.substring(0, Math.min(300,
                        startJson.length())));
        require(!startJson.contains("test-key-not-a-secret"),
                "ключ попал в ответ start");

        HybridReport stored = new HybridReportStore().load(report);
        require(HybridReport.COMPLETED.equals(stored.status()),
                "report.status: " + stored.status());
        require(stored.results().size() == 20, "report.results: "
                + stored.results().size());
        require(stored.day() == 30, "report.day: " + stored.day());
        require(stored.scenario().equals("run"), "report.scenario");
        require(Math.abs(stored.usdRub() - 82.14) < 1e-9,
                "report.usdRub: " + stored.usdRub());
        require(stored.cloudAvailableAtStart(), "report.cloudAvailableAtStart");
        require(stored.summary().total() == 20, "summary.total");
        require(stored.summary().local() == 19, "summary.local");
        require(stored.summary().cloud() == 1, "summary.cloud");
        require(stored.summary().privateLocal() == 4, "summary.privateLocal");
        require(stored.summary().fallbacks() == 1, "summary.fallbacks");
        require(stored.summary().savedRub() > 0.0, "summary.savedRub");
        require(stored.summary().savedPercent() > 0.0, "summary.savedPercent");
        require(stored.offline().isEmpty(), "offline до офлайн-хода");
        require(stored.finishedAt() != null, "report.finishedAt");

        AgentSession saved = fixture.store.find(sessionId).orElseThrow();
        require(saved.messages().size() == 40, "сообщений: "
                + saved.messages().size());
        require("Гибрид: локально + облако".equals(saved.title()),
                "title: " + saved.title());
        require("simple-1".equals(saved.messages().get(0).content())
                        || saved.messages().get(0).content().contains("17 × 23"),
                "первый вопрос: " + saved.messages().get(0).content());
        require(saved.messages().get(1).usage() != null
                        && saved.messages().get(1).usage().metrics() != null,
                "usage истории");
        require(fixture.saved.size() == 20, "сохранено ходов: "
                + fixture.saved.size());

        // Офлайн-сегмент после завершения прогона.
        HybridService.OfflineResponse online = service.setOffline(true);
        require(online.offlineSimulated(), "offlineSimulated");
        require(!online.cloudAvailable(), "cloudAvailable в офлайне");
        require(service.status().offlineSimulated(), "status.offlineSimulated");
        require(!service.status().cloudAvailable(), "status.cloudAvailable в офлайне");
        RecordingSink offlineSink = new RecordingSink();
        service.answerTurn(sessionId, "Сколько будет 19 × 21? Ответь числом.",
                offlineSink);
        Map<?, ?> offlineRoute = asMap(offlineSink.last("hybrid_route"),
                "offline hybrid_route");
        require("LOCAL".equals(offlineRoute.get("route")), "offline route");
        require("OFFLINE".equals(offlineRoute.get("reason")),
                "offline reason: " + offlineRoute.get("reason"));
        require(offlineRoute.get("offline").equals(true), "offline flag");

        HybridReport afterFirstOffline = new HybridReportStore().load(report);
        require(afterFirstOffline.offline().size() == 1,
                "offline после первого запроса: " + afterFirstOffline.offline().size());
        require(HybridReport.COMPLETED.equals(afterFirstOffline.status()),
                "offline не должен менять статус отчёта");
        require(afterFirstOffline.results().size() == 20,
                "offline не должен менять результаты");

        RecordingSink secondOffline = new RecordingSink();
        service.answerTurn(sessionId,
                "Верни строго JSON с ключами город, страна, население для Канберры. "
                        + "Без пояснений.", secondOffline);
        HybridReport afterSecondOffline = new HybridReportStore().load(report);
        require(afterSecondOffline.offline().size() == 2,
                "offline после второго запроса: "
                        + afterSecondOffline.offline().size());
        require(afterSecondOffline.offline().get(0).queryId().equals("offline-1"),
                "offline[0].queryId");
        require(afterSecondOffline.summary().local() == 19,
                "офлайн изменил счётчики прогона");
        require(fixture.saved.size() == 22, "сохранённых ходов: "
                + fixture.saved.size());

        HybridService.OfflineResponse onlineAgain = service.setOffline(false);
        require(!onlineAgain.offlineSimulated(), "offline выключен");
        require(onlineAgain.cloudAvailable(), "облако вернулось");

        HybridService.StopResponse stop = service.stop();
        require("stopped".equals(stop.status()), "stop.status: " + stop.status());
        require(!service.active(), "active после stop");
        require(!service.status().running(), "running после stop");
        service.stop();
        require(!service.active(), "повторный stop");

        // После stop режим выключен, но start создаёт новый прогон.
        HybridService.StartResponse restarted = service.start(sessionId);
        require(restarted.total() == 20, "повторный start.total");
        require(service.active(), "active после повторного start");
        HybridService.StopResponse restartedStop = service.stop();
        require("stopped".equals(restartedStop.status()), "повторный stop.status");
        HybridReport stoppedReport = new HybridReportStore().load(report);
        require(HybridReport.STOPPED.equals(stoppedReport.status()),
                "остановленный отчёт: " + stoppedReport.status());
        require(stoppedReport.results().isEmpty(),
                "остановленный отчёт с результатами: "
                        + stoppedReport.results().size());
    }

    private static Path writeQueries(Path root) throws Exception {
        ObjectNode node = JSON.createObjectNode();
        node.put("version", 1);
        ArrayNode questions = node.putArray("questions");
        for (int index = 1; index <= 16; index++) {
            ObjectNode item = questions.addObject();
            item.put("id", "simple-" + index);
            item.put("category", "simple");
            String question = index == 1
                    ? "Сколько будет 17 × 23? Ответь одним числом."
                    : "Простой вопрос номер " + index + "?";
            item.put("question", question);
            ObjectNode expect = item.putObject("expect");
            expect.put("route", "LOCAL_OR_CLOUD");
            if (index == 1) {
                expect.putArray("facts").addArray().add("999");
            }
            expect.put("minChars", 1);
        }
        for (int index = 1; index <= 4; index++) {
            ObjectNode item = questions.addObject();
            item.put("id", "private-" + index);
            item.put("category", "private");
            item.put("question", "Приватный запрос " + index
                    + ": резюме, телефон +7 916 000-00-0" + index + ".");
            ObjectNode expect = item.putObject("expect");
            expect.put("route", "LOCAL_ONLY");
            expect.put("minChars", 1);
        }
        ArrayNode offline = node.putArray("offline");
        ObjectNode first = offline.addObject();
        first.put("id", "offline-1");
        first.put("category", "simple");
        first.put("question", "Сколько будет 19 × 21? Ответь числом.");
        ObjectNode firstExpect = first.putObject("expect");
        firstExpect.put("route", "LOCAL_OR_CLOUD");
        firstExpect.putArray("facts").addArray().add("399");
        firstExpect.put("minChars", 1);
        ObjectNode second = offline.addObject();
        second.put("id", "offline-2");
        second.put("category", "simple");
        second.put("question", "Верни строго JSON с ключами город, страна, "
                + "население для Канберры. Без пояснений.");
        ObjectNode secondExpect = second.putObject("expect");
        secondExpect.put("route", "LOCAL_OR_CLOUD");
        secondExpect.put("format", "json");
        secondExpect.putArray("keys").add("город").add("страна").add("население");
        secondExpect.put("minChars", 1);
        Path file = root.resolve("queries.json");
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(node), StandardCharsets.UTF_8);
        return file;
    }

    private static HybridConfig config(Path queries, Path report) {
        Map<String, HybridConfig.Scenario> scenarios = new LinkedHashMap<>();
        scenarios.put("run", new HybridConfig.Scenario("run", queries.toString(),
                report.toString(), null));
        scenarios.put("smoke", new HybridConfig.Scenario("smoke", queries.toString(),
                report.resolveSibling("hybrid-smoke.json").toString(),
                List.of("simple-1")));
        return new HybridConfig(1, true, "qwen3.5:9b-mlx", 8192, 400,
                "deepseek-flash", 900, 120, 300, 1500, 5000, 1, 400, 0.0,
                "http://127.0.0.1:1", scenarios, null);
    }

    private static Map<String, Object> asMap(Object value, String what) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new AssertionError(what + " не Map: " + value);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) map;
        return result;
    }

    private static void expectConflict(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидался конфликт");
        } catch (HybridService.HybridException e) {
            require(e.conflict(), "ожидался conflict: " + e.getMessage());
            require(HybridService.HybridException.CODE_BUSY.equals(e.code()),
                    "код: " + e.code());
        }
    }

    private static void expectHybrid(Runnable action, String contains) {
        try {
            action.run();
            throw new AssertionError("ожидалась HybridException");
        } catch (HybridService.HybridException e) {
            require(e.getMessage() != null && e.getMessage().contains(contains),
                    "сообщение: " + e.getMessage());
            require(!e.conflict(), "неожиданный conflict");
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

    /** Сборка сервиса и фейков. */
    private static final class Fixture {
        private final InMemoryConversationStore store = new InMemoryConversationStore();
        private final AgentSession session;
        private final FakeLocal local = new FakeLocal();
        private final FakeCloud cloud = new FakeCloud();
        private final List<String> saved = new ArrayList<>();
        private final HybridService service;

        private Fixture(HybridConfig config, Path report) {
            this(config, report, null, 82.14);
        }

        private Fixture(HybridConfig config, Path report, String localFailure) {
            this(config, report, localFailure, 82.14);
        }

        private Fixture(HybridConfig config, Path report, String localFailure,
                        double usdRub) {
            if (localFailure != null) {
                this.local.failure = new IllegalStateException(localFailure);
            }
            Instant now = Instant.now();
            this.session = store.create(new AgentSession("s1", "Новый чат",
                    Mode.LOCAL, "qwen3.5:9b-mlx", "full", List.of(), Map.of(), null, 0,
                    AgentLimits.defaults(), now, now));
            this.service = new HybridService(config, local, cloud, store,
                    (sessionId, question, answer, usage) -> {
                        saved.add(question);
                        AgentSession current = store.find(sessionId).orElseThrow();
                        Instant at = Instant.now();
                        List<ru.pyshkov.huginn.core.AgentMessage> messages =
                                new ArrayList<>(current.messages());
                        messages.add(new ru.pyshkov.huginn.core.AgentMessage(
                                java.util.UUID.randomUUID().toString(),
                                ru.pyshkov.huginn.core.Role.USER, question, List.of(),
                                null, null, null, at));
                        messages.add(new ru.pyshkov.huginn.core.AgentMessage(
                                java.util.UUID.randomUUID().toString(),
                                ru.pyshkov.huginn.core.Role.ASSISTANT, answer,
                                List.of(), null, null, usage, at));
                        String title = messages.size() == 2
                                && "Новый чат".equals(current.title())
                                ? "Гибрид: локально + облако" : current.title();
                        store.save(new AgentSession(current.id(), title,
                                current.mode(), current.modelId(), current.strategy(),
                                messages, current.facts(), current.summary(),
                                current.summaryThrough(), current.limits(),
                                current.createdAt(), at));
                    }, new HybridReportStore(),
                    new CloudKeyGuard("test-key-not-a-secret", Map.of()), usdRub,
                    "run");
        }
    }

    private static final class FakeLocal implements ModelPort {
        private final List<ChatCommand> commands = new ArrayList<>();
        private RuntimeException failure;

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("qwen3.5:9b-mlx", "ollama", "local", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            commands.add(command);
            if (failure != null) {
                throw failure;
            }
            return new ChatResult("ok", List.of(), "stop",
                    new Usage(10, 1, null, 5L));
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<ru.pyshkov.huginn.core.AgentEvent> events) {
            return chat(command);
        }

        private List<String> purposes() {
            List<String> values = new ArrayList<>();
            for (ChatCommand command : commands) {
                values.add(command.purpose());
            }
            return values;
        }
    }

    private static final class FakeCloud extends CloudGateway {
        private boolean available = true;
        private int chats;

        private FakeCloud() {
            super("http://127.0.0.1:1", "deepseek-flash", "",
                    Duration.ofMillis(200), "http://127.0.0.1:1", 100, 0);
        }

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public Probe probe() {
            return new Probe(available, 1L, Instant.now(),
                    available ? null : "офлайн-проверка");
        }

        @Override
        public String reason() {
            return available ? null : "офлайн-проверка";
        }

        @Override
        public String keySource() {
            return "none";
        }

        @Override
        public Pricing pricing() {
            return new Pricing(new BigDecimal("0.15"), new BigDecimal("0.60"), "USD");
        }

        @Override
        public void setOfflineSimulated(boolean value) {
            this.available = !value;
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            chats++;
            return new ChatResult("999", List.of(), "stop",
                    new Usage(20, 5, null, 7L));
        }
    }

    private static final class RecordingSink implements EventSink {
        private final Map<String, Integer> counts = new LinkedHashMap<>();
        private final List<Sent> events = new ArrayList<>();

        @Override
        public void send(String name, Object payload) throws IOException {
            counts.merge(name, 1, Integer::sum);
            events.add(new Sent(name, payload));
        }

        private int count(String name) {
            return counts.getOrDefault(name, 0);
        }

        private Object last(String name) {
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
}
