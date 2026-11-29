package ru.pyshkov.huginn.agent.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.catalog.ToolBinding;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.catalog.ToolInvoker;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolResult;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Планировщик: создаёт задачи, запускает сбор и сводку по расписанию и пишет
 * каждый запуск в журнал. Работает в фоне процесса, без браузера и чата.
 */
public final class ScheduleService {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final ScheduleStore store;
    private final ScheduleConfig config;
    private final JobRegistry jobs;
    private final ToolCatalog catalog;
    private final ToolInvoker invoker;
    private final Clock clock;
    private final Map<String, TaskRuntime> runtimes = new ConcurrentHashMap<>();
    private final ScheduledExecutorService executor;

    private volatile boolean started;

    public ScheduleService(ScheduleStore store, ScheduleConfig config, JobRegistry jobs,
                           ToolCatalog catalog, ToolInvoker invoker, Clock clock) {
        this.store = store;
        this.config = config;
        this.jobs = jobs;
        this.catalog = catalog;
        this.invoker = invoker;
        this.clock = clock;
        this.executor = Executors.newScheduledThreadPool(4, task -> {
            Thread thread = new Thread(task, "huginn-scheduler");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Загружает включённые задачи и запускает расписание. */
    public synchronized void start() {
        if (started || !config.enabled()) {
            return;
        }
        started = true;
        for (ScheduleTask task : store.list()) {
            if (task.enabled()) {
                register(task);
            }
        }
    }

    public synchronized void stop() {
        started = false;
        runtimes.values().forEach(TaskRuntime::cancel);
        runtimes.clear();
        executor.shutdownNow();
    }

    public ScheduleTask create(ScheduleRequest request) {
        ScheduleRequest normalized = ScheduleValidation.request(request, config);
        requireTools();
        ScheduleTask task = new ScheduleTask(
                UUID.randomUUID().toString(),
                normalized.title(),
                QuoteMonitorJob.KIND,
                normalized.pair(),
                normalized.collectIntervalSeconds(),
                normalized.summaryIntervalSeconds(),
                true, 0, 0, 0, clock.instant());
        ScheduleTask saved = store.create(task);
        if (config.enabled()) {
            register(saved);
        }
        return saved;
    }

    public void delete(String id) {
        TaskRuntime runtime = runtimes.remove(id);
        if (runtime != null) {
            runtime.cancel();
        }
        store.delete(id);
    }

    public List<ScheduleTask> list() {
        return store.list();
    }

    public Optional<ScheduleTask> find(String id) {
        return store.find(id);
    }

    public List<ScheduleRun> runs(String id, int limit) {
        return store.runs(id, limit);
    }

    public Optional<ScheduleRun> lastRun(String id) {
        return store.lastRun(id);
    }

    public Optional<ScheduleRun> lastSummary(String id) {
        return store.lastSummary(id);
    }

    public Optional<Instant> nextRunAt(String id) {
        TaskRuntime runtime = runtimes.get(id);
        return runtime == null ? Optional.empty() : Optional.ofNullable(runtime.nextCollectAt);
    }

    /** Синхронный сбор для тестов. */
    public void collectOnce(String id) {
        TaskRuntime runtime = runtime(id);
        runCollect(runtime);
    }

    /** Синхронная сводка для тестов. */
    public void summaryOnce(String id) {
        TaskRuntime runtime = runtime(id);
        runSummary(runtime);
    }

    public boolean enabled() {
        return config.enabled();
    }

    public ScheduleConfig config() {
        return config;
    }

    private TaskRuntime runtime(String id) {
        TaskRuntime runtime = runtimes.get(id);
        if (runtime != null) {
            return runtime;
        }
        ScheduleTask task = store.find(id)
                .orElseThrow(() -> new ScheduleException("Задача не найдена: " + id));
        TaskRuntime created = new TaskRuntime(task);
        TaskRuntime previous = runtimes.putIfAbsent(id, created);
        return previous == null ? created : previous;
    }

    private void register(ScheduleTask task) {
        TaskRuntime runtime = new TaskRuntime(task);
        TaskRuntime previous = runtimes.put(task.id(), runtime);
        if (previous != null) {
            previous.cancel();
        }
        executor.execute(() -> runCollect(runtime));
        runtime.collectFuture = executor.scheduleWithFixedDelay(
                () -> runCollect(runtime), task.collectIntervalSeconds(),
                task.collectIntervalSeconds(), TimeUnit.SECONDS);
        runtime.nextCollectAt = clock.instant();
        runtime.nextSummaryAt = clock.instant().plusSeconds(task.summaryIntervalSeconds());
        runtime.summaryFuture = executor.scheduleWithFixedDelay(
                () -> runSummary(runtime), task.summaryIntervalSeconds(),
                task.summaryIntervalSeconds(), TimeUnit.SECONDS);
    }

    private void runCollect(TaskRuntime runtime) {
        synchronized (runtime.lock) {
            Instant startedAt = clock.instant();
            try {
                CollectOutcome outcome = jobs.get(runtime.task.kind())
                        .collect(runtime.task, caller(), config);
                store.addRun(runtime.task.id(), RunKind.COLLECT, startedAt, clock.instant(),
                        RunStatus.OK, config.collectTool(), outcome.detailJson());
            } catch (RuntimeException e) {
                store.addRun(runtime.task.id(), RunKind.COLLECT, startedAt, clock.instant(),
                        RunStatus.ERROR, config.collectTool(), errorJson(e));
            }
            runtime.nextCollectAt = clock.instant()
                    .plusSeconds(runtime.task.collectIntervalSeconds());
        }
    }

    private void runSummary(TaskRuntime runtime) {
        synchronized (runtime.lock) {
            Instant startedAt = clock.instant();
            ScheduleTask current = store.find(runtime.task.id()).orElse(runtime.task);
            int collects = current.collectCount();
            int errors = current.errorCount();
            try {
                SummaryOutcome outcome = jobs.get(current.kind())
                        .summary(current, caller(), config, collects, errors, startedAt);
                store.addRun(current.id(), RunKind.SUMMARY, startedAt, clock.instant(),
                        RunStatus.OK, config.readTool(), outcome.detailJson());
            } catch (RuntimeException e) {
                store.addRun(current.id(), RunKind.SUMMARY, startedAt, clock.instant(),
                        RunStatus.ERROR, config.readTool(), errorJson(e));
            }
            runtime.nextSummaryAt = clock.instant()
                    .plusSeconds(current.summaryIntervalSeconds());
        }
    }

    private void requireTools() {
        for (String name : List.of(config.collectTool(), config.saveTool(), config.readTool())) {
            Optional<ToolBinding> binding = catalog.find(name);
            if (binding.isEmpty()
                    || binding.get().kind() != ru.pyshkov.huginn.agent.catalog.ToolKind.MCP
                    || !config.server().equals(binding.get().source())) {
                throw new ScheduleUnavailableException("MCP-сервер " + config.server()
                        + " недоступен: нет инструмента " + name);            }
        }
    }

    private ToolCaller caller() {
        return (name, arguments) -> {
            Optional<ToolBinding> binding = catalog.find(name);
            if (binding.isEmpty()) {
                return new ToolResult(null, name, "Ошибка: инструмент недоступен: " + name, true);
            }
            JsonNode node = JSON.valueToTree(arguments);
            return invoker.invoke(binding.get(), node, new ToolContext("schedule", clock),
                    Duration.ofSeconds(config.toolTimeoutSeconds()));
        };
    }

    private static String errorJson(RuntimeException error) {
        String message = error.getMessage();
        String text = message == null || message.isBlank()
                ? error.getClass().getSimpleName() : message;
        try {
            return JSON.writeValueAsString(Map.of("error", text));
        } catch (Exception e) {
            return "{\"error\":\"ошибка\"}";
        }
    }

    private static final class TaskRuntime {

        private final ScheduleTask task;
        private final Object lock = new Object();
        private volatile ScheduledFuture<?> collectFuture;
        private volatile ScheduledFuture<?> summaryFuture;
        private volatile Instant nextCollectAt;
        private volatile Instant nextSummaryAt;

        private TaskRuntime(ScheduleTask task) {
            this.task = task;
        }

        private void cancel() {
            if (collectFuture != null) {
                collectFuture.cancel(false);
            }
            if (summaryFuture != null) {
                summaryFuture.cancel(false);
            }
        }
    }
}
