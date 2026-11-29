package ru.pyshkov.huginn.agent.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.catalog.ToolBinding;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.catalog.ToolInvoker;
import ru.pyshkov.huginn.agent.store.SqliteScheduleStore;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.ToolSpec;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Проверка планировщика без сети: фальшивые MCP-инструменты и SQLite. */
public final class ScheduleServiceSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("schedule-service-test");
        String db = dir.resolve("huginn.db").toString();
        SqliteScheduleStore store = new SqliteScheduleStore(db);
        FakeMonitor monitor = new FakeMonitor();
        ScheduleConfig manual = new ScheduleConfig(false, "monitor", "collect_quote",
                "save_quote", "read_period", "ETHUSD", 30, 120, 5, 15);
        ScheduleService service = service(store, monitor, manual);

        ScheduleTask task = service.create(new ScheduleRequest("", "ETH/USD", 8, 24));
        require("ETHUSD".equals(task.pair()), "пара не нормализована: " + task.pair());
        require(service.list().size() == 1, "задача не создана");
        require(service.nextRunAt(task.id()).isEmpty(),
                "при disabled-конфиге задача не должна планироваться");

        service.collectOnce(task.id());
        service.collectOnce(task.id());
        service.collectOnce(task.id());
        ScheduleTask collected = store.find(task.id()).orElseThrow();
        require(collected.collectCount() == 3, "сборов: " + collected.collectCount());
        require(collected.errorCount() == 0, "ошибок: " + collected.errorCount());

        service.summaryOnce(task.id());
        JsonNode first = summary(service, task.id());
        require(first.path("quoteCount").asInt() == 3,
                "в первой сводке замеров: " + first.path("quoteCount").asInt());
        require(first.path("collectCount").asInt() == 3, "сборов в сводке");
        require(first.path("errorCount").asInt() == 0, "ошибок в сводке");
        require(first.path("text").asText().contains("замеров 3"),
                "текст сводки: " + first.path("text").asText());

        service.collectOnce(task.id());
        service.summaryOnce(task.id());
        JsonNode second = summary(service, task.id());
        require(second.path("quoteCount").asInt() == 4,
                "во второй сводке замеров: " + second.path("quoteCount").asInt());
        require(second.path("collectCount").asInt() == 4, "сборов во второй сводке");
        require("100.10".equals(second.path("first").path("last").asText()),
                "первый замер второй сводки: " + second.path("first"));
        require("103.40".equals(second.path("last").path("last").asText()),
                "последний замер второй сводки: " + second.path("last"));

        monitor.failCollect = true;
        service.collectOnce(task.id());
        ScheduleTask failed = store.find(task.id()).orElseThrow();
        require(failed.errorCount() == 1, "ошибка не записана: " + failed.errorCount());
        service.summaryOnce(task.id());
        JsonNode withError = summary(service, task.id());
        require(withError.path("errorCount").asInt() == 1,
                "ошибка не попала в сводку: " + withError);
        require(withError.path("quoteCount").asInt() == 4,
                "ошибка не должна терять замеры");
        monitor.failCollect = false;

        requireError(() -> service.create(new ScheduleRequest("x", "??", 8, 24)),
                "некорректная пара");
        requireError(() -> service.create(new ScheduleRequest("x", "ETHUSD", 8, 4)),
                "сводка чаще сбора");
        requireError(() -> service.create(new ScheduleRequest("x", "ETHUSD", 1, 24)),
                "сбор меньше минимума");
        requireError(() -> new JobRegistry(List.of(new QuoteMonitorJob())).get("NOPE"),
                "неизвестный тип задачи");

        service.delete(task.id());
        require(store.find(task.id()).isEmpty(), "задача не удалена");
        require(store.runs(task.id(), 10).isEmpty(), "журнал не удалён");

        automatic(store, monitor);
        System.out.println("ScheduleServiceSelfTest OK");
    }

    private static void automatic(SqliteScheduleStore store, FakeMonitor monitor) throws Exception {
        ScheduleConfig enabled = new ScheduleConfig(true, "monitor", "collect_quote",
                "save_quote", "read_period", "ETHUSD", 30, 120, 5, 15);
        ScheduleService service = service(store, monitor, enabled);
        service.start();
        ScheduleTask task = service.create(new ScheduleRequest("авто", "ETHUSD", 30, 120));
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline
                && store.find(task.id()).orElseThrow().collectCount() == 0) {
            Thread.sleep(50);
        }
        require(store.find(task.id()).orElseThrow().collectCount() >= 1,
                "автоматический сбор не прошёл");
        require(service.nextRunAt(task.id()).isPresent(), "nextRunAt не задан");
        service.stop();

        int before = store.find(task.id()).orElseThrow().collectCount();
        ScheduleService restarted = service(store, monitor, enabled);
        restarted.start();
        require(restarted.list().stream().anyMatch(item -> item.id().equals(task.id())),
                "после перезапуска задача потерялась");
        require(restarted.nextRunAt(task.id()).isPresent(),
                "после перезапуска расписание не восстановлено");
        long restartDeadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < restartDeadline
                && store.find(task.id()).orElseThrow().collectCount() == before) {
            Thread.sleep(50);
        }
        require(store.find(task.id()).orElseThrow().collectCount() > before,
                "после перезапуска сбор не возобновился");
        restarted.delete(task.id());
        restarted.stop();
    }

    private static JsonNode summary(ScheduleService service, String id) throws Exception {
        ScheduleRun run = service.lastSummary(id)
                .orElseThrow(() -> new AssertionError("сводки нет"));
        require(run.status() == RunStatus.OK, "сводка с ошибкой");
        return JSON.readTree(run.detailJson());
    }

    private static ScheduleService service(SqliteScheduleStore store, FakeMonitor monitor,
                                           ScheduleConfig config) {
        List<ToolBinding> bindings = new ArrayList<>();
        bindings.add(ToolBinding.mcp(monitor.tool("collect_quote"), "monitor"));
        bindings.add(ToolBinding.mcp(monitor.tool("save_quote"), "monitor"));
        bindings.add(ToolBinding.mcp(monitor.tool("read_period"), "monitor"));
        ToolCatalog catalog = new ToolCatalog(bindings);
        return new ScheduleService(store, config,
                new JobRegistry(List.of(new QuoteMonitorJob())), catalog,
                new ToolInvoker(), Clock.systemUTC());
    }

    private static void requireError(Runnable action, String message) {
        boolean failed = false;
        try {
            action.run();
        } catch (ScheduleException e) {
            failed = true;
        }
        require(failed, message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    /** Фальшивые инструменты: без сети, с накоплением в памяти. */
    static final class FakeMonitor {

        private static final String[] PRICES =
                {"100.10", "101.20", "102.30", "103.40", "104.50"};
        private final List<BigDecimal> quotes = new ArrayList<>();
        private int next;
        boolean failCollect;

        ToolPort tool(String name) {
            return new ToolPort() {
                @Override
                public ToolSpec spec() {
                    ObjectNode schema = JSON.createObjectNode().put("type", "object");
                    return new ToolSpec(name, "тестовый " + name, schema);
                }

                @Override
                public ToolResult execute(JsonNode arguments, ToolContext context) {
                    return switch (name) {
                        case "collect_quote" -> collect();
                        case "save_quote" -> save(arguments);
                        case "read_period" -> read();
                        default -> new ToolResult(null, name, "нет такого", true);
                    };
                }
            };
        }

        private ToolResult collect() {
            if (failCollect) {
                return new ToolResult(null, "collect_quote", "Ошибка: Kraken недоступен", true);
            }
            String last = PRICES[Math.min(next, PRICES.length - 1)];
            next++;
            ObjectNode result = JSON.createObjectNode();
            result.put("pair", "ETHUSD");
            result.put("last", last);
            result.put("volume24h", "1000.0");
            result.put("trades24h", 10);
            result.put("retrievedAt", Instant.now().toString());
            result.put("source", "kraken");
            return new ToolResult(null, "collect_quote", result.toString(), false);
        }

        private ToolResult save(JsonNode arguments) {
            BigDecimal last = new BigDecimal(arguments.path("quote").path("last").asText());
            if (!quotes.contains(last)) {
                quotes.add(last);
            }
            ObjectNode result = JSON.createObjectNode();
            result.put("saved", true);
            result.put("id", quotes.size());
            result.put("total", quotes.size());
            result.put("scheduleId", arguments.path("scheduleId").asText());
            return new ToolResult(null, "save_quote", result.toString(), false);
        }

        private ToolResult read() {
            ObjectNode result = JSON.createObjectNode();
            result.put("scheduleId", "test");
            result.put("count", quotes.size());
            if (!quotes.isEmpty()) {
                BigDecimal min = quotes.stream().min(BigDecimal::compareTo).orElseThrow();
                BigDecimal max = quotes.stream().max(BigDecimal::compareTo).orElseThrow();
                BigDecimal sum = quotes.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
                result.put("min", min.setScale(2).toPlainString());
                result.put("max", max.setScale(2).toPlainString());
                result.put("avg", sum.divide(BigDecimal.valueOf(quotes.size()), 2,
                        java.math.RoundingMode.HALF_UP).toPlainString());
                ObjectNode first = result.putObject("first");
                first.put("at", Instant.now().toString());
                first.put("last", quotes.get(0).setScale(2).toPlainString());
                ObjectNode last = result.putObject("last");
                last.put("at", Instant.now().toString());
                last.put("last", quotes.get(quotes.size() - 1).setScale(2).toPlainString());
            }
            return new ToolResult(null, "read_period", result.toString(), false);
        }
    }
}
