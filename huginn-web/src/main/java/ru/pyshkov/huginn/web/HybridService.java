package ru.pyshkov.huginn.web;

import ru.pyshkov.huginn.agent.hybrid.CloudGateway;
import ru.pyshkov.huginn.agent.hybrid.HybridConfig;
import ru.pyshkov.huginn.agent.hybrid.HybridCost;
import ru.pyshkov.huginn.agent.hybrid.HybridEngine;
import ru.pyshkov.huginn.agent.hybrid.HybridExpect;
import ru.pyshkov.huginn.agent.hybrid.HybridOutcome;
import ru.pyshkov.huginn.agent.hybrid.HybridQuery;
import ru.pyshkov.huginn.agent.hybrid.HybridQuestionLoader;
import ru.pyshkov.huginn.agent.hybrid.HybridReport;
import ru.pyshkov.huginn.agent.hybrid.HybridReportStore;
import ru.pyshkov.huginn.agent.hybrid.HybridRouter;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.GenerationCancelledException;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Usage;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Один активный гибридный прогон Дня 30 и офлайн-сегмент после него.
 *
 * <p>Прогон идёт в основном чате: клиент присылает запросы плана по порядку,
 * сервис выполняет ход через {@link HybridEngine}, отправляет
 * {@code hybrid_route} перед {@code final}, сохраняет обычный ход и пишет
 * partial-отчёт. После завершения режим остаётся включённым, чтобы можно было
 * отправить офлайн-запросы: они пишутся в {@code offline} отчёта и не меняют
 * счётчики прогона. Одновременно разрешён только один прогон.</p>
 */
public class HybridService {

    /** Сохранение хода; боевая реализация — {@code AgentService::saveHybridTurn}. */
    @FunctionalInterface
    public interface HybridTurnSaver {
        void save(String sessionId, String question, String answer, Usage usage);
    }

    private final HybridConfig config;
    private final String scenario;
    private final ModelPort local;
    private final CloudGateway cloud;
    private final ConversationStore conversations;
    private final HybridTurnSaver saver;
    private final HybridReportStore reports;
    private final CloudKeyGuard guard;
    private final double usdRub;
    private final HybridQuestionLoader loader = new HybridQuestionLoader();
    private final Object lock = new Object();

    private volatile Run run;
    private volatile boolean mode;
    private volatile boolean offlineSimulated;
    private volatile HybridEngine engine;

    public HybridService(HybridConfig config, ModelPort local, CloudGateway cloud,
                         ConversationStore conversations, HybridTurnSaver saver,
                         HybridReportStore reports, CloudKeyGuard guard,
                         double usdRub, String scenario) {
        if (config == null) {
            throw new IllegalArgumentException("Конфигурация Дня 30 обязательна");
        }
        if (local == null) {
            throw new IllegalArgumentException("Локальная модель обязательна");
        }
        if (cloud == null) {
            throw new IllegalArgumentException("Облачный шлюз обязателен");
        }
        if (conversations == null) {
            throw new IllegalArgumentException("Хранилище сессий обязательно");
        }
        if (saver == null) {
            throw new IllegalArgumentException("Сохранение хода обязательно");
        }
        if (reports == null) {
            throw new IllegalArgumentException("Хранилище отчётов обязательно");
        }
        if (guard == null) {
            throw new IllegalArgumentException("Проверка ключа в клиенте обязательна");
        }
        this.config = config;
        this.local = local;
        this.cloud = cloud;
        this.conversations = conversations;
        this.saver = saver;
        this.reports = reports;
        this.guard = guard;
        this.usdRub = usdRub > 0.0 ? usdRub : HybridCost.DEFAULT_USD_RUB;
        this.scenario = effectiveScenario(config, scenario);
    }

    /** Гибридный режим включён в чате (идёт прогон или офлайн-сегмент). */
    public boolean active() {
        return mode;
    }

    /**
     * Начинает прогон.
     *
     * @param sessionId сессия основного чата
     * @return план запросов
     */
    public StartResponse start(String sessionId) {
        synchronized (lock) {
            requireUsableConfig();
            Run current = run;
            if (current != null && HybridReport.RUNNING.equals(current.status)) {
                throw HybridException.conflict("Гибридный прогон уже идёт: "
                        + current.runId);
            }
            if (sessionId == null || sessionId.isBlank()) {
                throw new HybridException("sessionId обязателен");
            }
            String session = sessionId.strip();
            HybridConfig.Scenario scenarioConfig = config.scenario(scenario);
            if (scenarioConfig == null) {
                throw new HybridException("Сценарий не найден: " + scenario);
            }
            if (conversations.find(session).isEmpty()) {
                throw new HybridException("Сессия не найдена: " + session);
            }
            List<HybridQuery> queries;
            List<HybridQuery> offline;
            Path queriesPath;
            try {
                queriesPath = Path.of(scenarioConfig.queriesPath());
                queries = loader.load(queriesPath, scenarioConfig.ids());
                offline = loader.offline(queriesPath);
            } catch (RuntimeException e) {
                throw HybridException.failed("Не удалось прочитать запросы Дня 30: "
                        + message(e), e);
            }
            if (queries.isEmpty()) {
                throw new HybridException("Список запросов прогона пуст");
            }
            HybridEngine ready = engine();
            try {
                // Первый локальный запрос грузит модель 10–20 с: в прогоне это
                // выглядело бы зависанием на первом вопросе.
                ready.warmUp();
            } catch (RuntimeException e) {
                throw HybridException.failed("Локальная модель недоступна: "
                        + message(e), e);
            }
            Run fresh = new Run(UUID.randomUUID().toString(), scenario, session,
                    queries, offline, Instant.now(), cloud.available());
            mode = true;
            run = fresh;
            try {
                writeReport(fresh, HybridReport.RUNNING);
            } catch (RuntimeException e) {
                fresh.status = HybridReport.FAILED;
                fresh.error = "Не удалось записать отчёт: " + message(e);
                fresh.finishedAt = Instant.now().toString();
                mode = false;
                throw HybridException.failed(fresh.error, e);
            }
            return new StartResponse(fresh.scenario, queries.size(), plan(fresh));
        }
    }

    /**
     * Останавливает прогон. Идемпотентно: без активного прогона просто
     * выключает режим.
     *
     * @return статус {@code stopped}
     */
    public StopResponse stop() {
        synchronized (lock) {
            Run current = run;
            if (current != null && HybridReport.RUNNING.equals(current.status)) {
                current.status = HybridReport.STOPPED;
                current.error = "Остановлено пользователем";
                current.finishedAt = Instant.now().toString();
                writeQuietly(current, HybridReport.STOPPED);
            }
            mode = false;
            return new StopResponse(HybridReport.STOPPED);
        }
    }

    /** Статус режима для панели и итоговой строки. */
    public Status status() {
        synchronized (lock) {
            Run current = run;
            boolean running = mode && current != null
                    && HybridReport.RUNNING.equals(current.status);
            boolean completed = mode && current != null
                    && HybridReport.COMPLETED.equals(current.status);
            HybridReport.Summary summary = current == null
                    ? HybridCost.summarize(List.of(), 0)
                    : HybridCost.summarize(current.results, current.plan.size());
            boolean cloudAvailable = cloud.available();
            String cloudReason = cloudAvailable ? null : cloud.reason();
            boolean keyInClient;
            try {
                keyInClient = guard.checkStatic().keyInClient();
            } catch (RuntimeException e) {
                keyInClient = false;
            }
            LastRoute lastRoute = null;
            if (current != null && !current.results.isEmpty()) {
                HybridOutcome last = current.results.get(current.results.size() - 1);
                lastRoute = new LastRoute(last.route(), last.reason(), last.latencyMs());
            }
            return new Status(config.usable(), running, completed,
                    current == null ? scenario : current.scenario,
                    current == null ? 0 : current.nextIndex,
                    current == null ? 0 : current.plan.size(),
                    config.localModel(), config.cloudModel(), cloudAvailable,
                    cloudReason, offlineSimulated, cloud.keySource(), keyInClient,
                    "server", counters(summary), lastRoute);
        }
    }

    /**
     * Переключает офлайн-проверку: облако становится недоступным.
     *
     * @param enabled включить имитацию офлайна
     * @return признак офлайна и доступность облака
     */
    public OfflineResponse setOffline(boolean enabled) {
        synchronized (lock) {
            offlineSimulated = enabled;
            cloud.setOfflineSimulated(enabled);
            return new OfflineResponse(enabled, cloud.available());
        }
    }

    /**
     * Выполняет один ход: запрос плана или офлайн-сообщение после прогона.
     *
     * @param sessionId сессия прогона
     * @param content   текст сообщения
     * @param sink      приёмник SSE-событий
     */
    public void answerTurn(String sessionId, String content, EventSink sink) {
        Turn turn = beginTurn(sessionId, content);
        HybridOutcome outcome;
        try {
            outcome = engine().run(turn.query, turn.cloudAvailable,
                    event -> forward(sink, event));
        } catch (GenerationCancelledException e) {
            abort(e.reason());
            throw e;
        } catch (RuntimeException e) {
            String error = "HYBRID: ход не выполнен: " + message(e);
            fail(turn.run, error);
            throw HybridException.failed(error, e);
        }
        emit(sink, "hybrid_route", routePayload(turn, outcome));
        completeTurn(turn, outcome);
        emit(sink, "final", finalPayload(outcome));
    }

    /** Проверяет режим, сессию и порядок запросов, готовит ход. */
    private Turn beginTurn(String sessionId, String content) {
        synchronized (lock) {
            Run current = run;
            if (current == null) {
                throw HybridException.failed("Гибридный режим не запущен");
            }
            String actual = content == null ? "" : content.strip();
            if (HybridReport.RUNNING.equals(current.status)) {
                if (!current.sessionId.equals(sessionId)) {
                    String error = "DAY30: запрос пришёл из чужой сессии: " + sessionId;
                    stopQuietly(current, error);
                    throw HybridException.failed(error, null);
                }
                if (current.nextIndex >= current.plan.size()) {
                    String error = "DAY30: план прогона исчерпан";
                    stopQuietly(current, error);
                    throw HybridException.failed(error, null);
                }
                HybridQuery expected = current.plan.get(current.nextIndex);
                if (!expected.text().strip().equals(actual)) {
                    String error = "DAY30: нарушен порядок запросов. Ожидался запрос "
                            + expected.id();
                    stopQuietly(current, error);
                    throw HybridException.failed(error, null);
                }
                return new Turn(current, expected, actual, false, cloud.available());
            }
            // Прогон завершён или остановлен: работает офлайн-сегмент, но
            // только пока режим включён (после stop() ChatController сюда не
            // попадает).
            HybridQuery offline = findOffline(current, actual);
            if (offline == null) {
                offline = new HybridQuery("offline-manual-"
                        + (current.offlineRecords.size() + 1), "offline", actual, actual,
                        new HybridExpect(HybridExpect.LOCAL_OR_CLOUD, List.of(), null,
                                List.of(), null, null, null, config.minAnswerChars()));
            }
            return new Turn(current, offline, actual, true, cloud.available());
        }
    }

    private static HybridQuery findOffline(Run run, String content) {
        for (HybridQuery query : run.offline) {
            if (query.text().strip().equals(content)) {
                return query;
            }
        }
        return null;
    }

    private void completeTurn(Turn turn, HybridOutcome outcome) {
        synchronized (lock) {
            Run current = turn.run;
            if (run != current) {
                throw new GenerationCancelledException("user");
            }
            if (turn.offline) {
                saver.save(current.sessionId, turn.question, outcome.answer(),
                        historyUsage(outcome));
                if (HybridRouter.OFFLINE.equals(outcome.reason())) {
                    current.offlineRecords.add(new HybridReport.Offline(outcome.queryId(),
                            outcome.route(), outcome.reason(), outcome.localValid(),
                            outcome.latencyMs(), outcome.answerChars()));
                }
                if (current.finishedAt != null) {
                    writeQuietly(current, current.status);
                }
                return;
            }
            if (!HybridReport.RUNNING.equals(current.status)) {
                throw new GenerationCancelledException("user");
            }
            current.results.add(outcome);
            current.nextIndex++;
            try {
                saver.save(current.sessionId, turn.question, outcome.answer(),
                        historyUsage(outcome));
            } catch (RuntimeException e) {
                String error = "DAY30: не удалось сохранить ход: " + message(e);
                fail(current, error);
                throw HybridException.failed(error, e);
            }
            if (current.nextIndex >= current.plan.size()) {
                finishRun(current);
            } else {
                try {
                    writeReport(current, HybridReport.RUNNING);
                } catch (RuntimeException e) {
                    String error = "DAY30: не удалось записать отчёт: " + message(e);
                    fail(current, error);
                    throw HybridException.failed(error, e);
                }
            }
        }
    }

    private void finishRun(Run current) {
        current.status = HybridReport.COMPLETED;
        current.error = null;
        current.finishedAt = Instant.now().toString();
        try {
            writeReport(current, HybridReport.COMPLETED);
        } catch (RuntimeException e) {
            current.status = HybridReport.FAILED;
            current.error = "DAY30: не удалось записать отчёт: " + message(e);
            mode = false;
            writeQuietly(current, HybridReport.FAILED);
            throw HybridException.failed(current.error, e);
        }
        // Режим остаётся включённым: после прогона доступен офлайн-сегмент.
        mode = true;
    }

    /** Сбой прогона: failed, отчёт, режим выключен. */
    private void fail(Run current, String error) {
        synchronized (lock) {
            if (current == null || !HybridReport.RUNNING.equals(current.status)) {
                mode = false;
                return;
            }
            current.status = HybridReport.FAILED;
            current.error = error;
            current.finishedAt = Instant.now().toString();
            mode = false;
            writeQuietly(current, HybridReport.FAILED);
        }
    }

    /** Остановка по нарушению порядка или чужой сессии. */
    private void stopQuietly(Run current, String error) {
        current.status = HybridReport.STOPPED;
        current.error = error;
        current.finishedAt = Instant.now().toString();
        mode = false;
        writeQuietly(current, HybridReport.STOPPED);
    }

    /**
     * Отмена: partial со статусом stopped, режим выключается, исключение
     * пробрасывает вызывающий.
     *
     * @param reason причина отмены
     */
    public void abort(String reason) {
        synchronized (lock) {
            Run current = run;
            if (current == null || !HybridReport.RUNNING.equals(current.status)) {
                mode = false;
                return;
            }
            current.status = HybridReport.STOPPED;
            current.error = "Прогон остановлен: "
                    + (reason == null || reason.isBlank() ? "cancelled" : reason);
            current.finishedAt = Instant.now().toString();
            mode = false;
            writeQuietly(current, HybridReport.STOPPED);
        }
    }

    private void forward(EventSink sink, AgentEvent event) {
        if (event instanceof AgentEvent.ModelDelta delta) {
            emit(sink, "model_delta", Map.of("text", delta.text() == null
                    ? "" : delta.text()));
        } else if (event instanceof AgentEvent.UsageUpdated updated) {
            emit(sink, "usage", usagePayload(updated.usage()));
        }
    }

    private void emit(EventSink sink, String name, Object payload) {
        try {
            sink.send(name, payload);
        } catch (GenerationCancelledException e) {
            throw e;
        } catch (IOException e) {
            throw new GenerationCancelledException("client", e);
        } catch (RuntimeException e) {
            throw new GenerationCancelledException("client", e);
        }
    }

    private static Map<String, Object> routePayload(Turn turn, HybridOutcome outcome) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("queryId", outcome.queryId());
        payload.put("category", outcome.category());
        payload.put("route", outcome.route());
        payload.put("reason", outcome.reason());
        payload.put("detail", outcome.validationCode());
        payload.put("localAttempt", outcome.localAttempt());
        payload.put("localValid", outcome.localValid());
        payload.put("latencyMs", outcome.latencyMs());
        payload.put("promptTokens", outcome.promptTokens());
        payload.put("completionTokens", outcome.completionTokens());
        payload.put("costRub", outcome.costRub());
        payload.put("cloudAvailable", outcome.cloudAvailable());
        payload.put("offline", turn.offline || HybridRouter.OFFLINE.equals(outcome.reason()));
        return payload;
    }

    private Map<String, Object> finalPayload(HybridOutcome outcome) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("content", outcome.answer());
        payload.put("model", HybridOutcome.CLOUD.equals(outcome.route())
                ? config.cloudModel() : config.localModel());
        return payload;
    }

    private static Map<String, Object> usagePayload(Usage usage) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (usage == null) {
            payload.put("promptTokens", 0);
            payload.put("completionTokens", 0);
            payload.put("totalTokens", 0);
            payload.put("durationMs", 0L);
            return payload;
        }
        int prompt = usage.promptTokens() == null ? 0 : usage.promptTokens();
        int completion = usage.completionTokens() == null ? 0 : usage.completionTokens();
        payload.put("promptTokens", prompt);
        payload.put("completionTokens", completion);
        payload.put("totalTokens", prompt + completion);
        payload.put("durationMs", usage.durationMs() == null ? 0L : usage.durationMs());
        payload.put("tokensPerSecond", usage.tokensPerSecond());
        payload.put("model", usage.metrics() == null ? null : usage.metrics().model());
        return payload;
    }

    private Usage historyUsage(HybridOutcome outcome) {
        ModelMetrics metrics = new ModelMetrics(0, 0, 0, outcome.latencyMs(), 0,
                outcome.promptTokens(), outcome.completionTokens(),
                config.localNumCtx(), modelName(outcome), null, 0);
        return new Usage(outcome.promptTokens(), outcome.completionTokens(), null,
                outcome.latencyMs(), metrics);
    }

    private String modelName(HybridOutcome outcome) {
        return HybridOutcome.CLOUD.equals(outcome.route())
                ? config.cloudModel() : config.localModel();
    }

    private HybridEngine engine() {
        HybridEngine current = engine;
        if (current != null) {
            return current;
        }
        synchronized (lock) {
            current = engine;
            if (current == null) {
                HybridCost cost = new HybridCost(cloud.pricing(), usdRub);
                current = new HybridEngine(config, local, cloud, cost);
                engine = current;
            }
            return current;
        }
    }

    private void requireUsableConfig() {
        if (!config.configured()) {
            throw new HybridException(config.problem());
        }
        if (!config.enabled()) {
            throw new HybridException("Гибридный режим выключен в "
                    + "config/day30/hybrid.json");
        }
        if (config.scenario(scenario) == null) {
            throw new HybridException("Сценарий не найден: " + scenario);
        }
        if (config.scenario(scenario).reportPath().isBlank()) {
            throw new HybridException("Не задан путь отчёта сценария " + scenario);
        }
    }

    private HybridConfig.Scenario scenarioConfig(Run current) {
        HybridConfig.Scenario scenarioConfig = config.scenario(current.scenario);
        if (scenarioConfig == null || scenarioConfig.reportPath().isBlank()) {
            throw new IllegalStateException("Не задан путь отчёта сценария "
                    + current.scenario);
        }
        return scenarioConfig;
    }

    private void writeReport(Run current, String status) {
        String finished = HybridReport.RUNNING.equals(status) ? null : current.finishedAt;
        HybridReport report = HybridReport.create(current.scenario,
                        current.startedAt.toString(), config.localModel(),
                        config.cloudModel(), config.localNumCtx(),
                        config.localMaxOutputTokens(), config.cloudMaxOutputTokens(),
                        usdRub, current.cloudAvailableAtStart)
                .withResults(results(current), HybridCost.summarize(current.results,
                        current.plan.size()))
                .withStatus(status, finished)
                .withOffline(List.copyOf(current.offlineRecords));
        reports.save(report, Path.of(scenarioConfig(current).reportPath()));
    }

    private static List<HybridReport.Result> results(Run current) {
        List<HybridReport.Result> results = new ArrayList<>(current.results.size());
        for (HybridOutcome outcome : current.results) {
            results.add(new HybridReport.Result(outcome.queryId(), outcome.category(),
                    outcome.expectedRoute(), outcome.route(), outcome.reason(),
                    outcome.localAttempt(), outcome.localValid(),
                    outcome.validationCode(), outcome.latencyMs(),
                    outcome.promptTokens(), outcome.completionTokens(),
                    outcome.costRub(), outcome.allCloudRub(),
                    outcome.localPromptChars(), outcome.localPromptTokens(),
                    outcome.localAnswerTokens(), outcome.cloudAvailable(),
                    outcome.answerChars(), outcome.error()));
        }
        return List.copyOf(results);
    }

    private void writeQuietly(Run current, String status) {
        try {
            writeReport(current, status);
        } catch (RuntimeException ignored) {
            // Partial-запись не должна маскировать исходную причину остановки.
        }
    }

    private static List<PlanEntry> plan(Run current) {
        List<PlanEntry> plan = new ArrayList<>(current.plan.size());
        for (HybridQuery query : current.plan) {
            plan.add(new PlanEntry(query.id(), query.category(), query.text()));
        }
        return List.copyOf(plan);
    }

    private static Counter counters(HybridReport.Summary summary) {
        return new Counter(summary.local(), summary.cloud(), summary.privateLocal(),
                summary.longContext(), summary.fallbacks(), summary.actualCloudRub(),
                summary.allCloudRub(), summary.savedRub(), summary.keptChars(),
                summary.keptPromptTokens(), summary.keptAnswerTokens(),
                summary.localSharePercent());
    }

    private static String effectiveScenario(HybridConfig config, String requested) {
        String value = requested == null ? "" : requested.strip();
        if (!value.isEmpty() && config.scenario(value) != null) {
            return value;
        }
        return config.defaultScenario();
    }

    private static String message(Throwable e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    /** План, запрос и признаки одного хода. */
    private record Turn(Run run, HybridQuery query, String question, boolean offline,
                        boolean cloudAvailable) {
    }

    /** Состояние активного прогона. */
    private static final class Run {
        private final String runId;
        private final String scenario;
        private final String sessionId;
        private final List<HybridQuery> plan;
        private final List<HybridQuery> offline;
        private final Instant startedAt;
        private final boolean cloudAvailableAtStart;
        private final List<HybridOutcome> results = new ArrayList<>();
        private final List<HybridReport.Offline> offlineRecords = new ArrayList<>();
        private volatile int nextIndex;
        private volatile String status = HybridReport.RUNNING;
        private volatile String error;
        private volatile String finishedAt;

        private Run(String runId, String scenario, String sessionId,
                    List<HybridQuery> plan, List<HybridQuery> offline,
                    Instant startedAt, boolean cloudAvailableAtStart) {
            this.runId = runId;
            this.scenario = scenario;
            this.sessionId = sessionId;
            this.plan = List.copyOf(plan);
            this.offline = List.copyOf(offline);
            this.startedAt = startedAt;
            this.cloudAvailableAtStart = cloudAvailableAtStart;
        }
    }

    /** Статус режима. */
    public record Status(boolean enabled, boolean running, boolean completed,
                         String scenario, int index, int total, String localModel,
                         String cloudModel, boolean cloudAvailable, String cloudReason,
                         boolean offlineSimulated, String keySource,
                         boolean keyInClient, String proxy, Counter counters,
                         LastRoute lastRoute) {
        public Status {
            scenario = scenario == null ? "" : scenario;
            localModel = localModel == null ? "" : localModel;
            cloudModel = cloudModel == null ? "" : cloudModel;
            cloudReason = cloudReason == null || cloudReason.isBlank()
                    ? null : cloudReason;
            keySource = keySource == null ? "none" : keySource;
            proxy = proxy == null ? "server" : proxy;
            counters = counters == null
                    ? new Counter(0, 0, 0, 0, 0, 0.0, 0.0, 0.0, 0, 0, 0, 0.0)
                    : counters;
        }
    }

    /** Счётчики прогона для статуса. */
    public record Counter(int local, int cloud, int privateLocal, int longContext,
                          int fallbacks, double actualCloudRub, double allCloudRub,
                          double savedRub, long keptChars, long keptPromptTokens,
                          long keptAnswerTokens, double localSharePercent) {
    }

    /** Последний маршрут прогона. */
    public record LastRoute(String route, String reason, long latencyMs) {
    }

    /** Ответ start: сценарий, всего запросов и план. */
    public record StartResponse(String scenario, int total, List<PlanEntry> queries) {
        public StartResponse {
            queries = queries == null ? List.of() : List.copyOf(queries);
        }
    }

    /** Один запрос плана. */
    public record PlanEntry(String id, String category, String text) {
    }

    /** Ответ stop. */
    public record StopResponse(String status) {
    }

    /** Ответ переключателя офлайна. */
    public record OfflineResponse(boolean offlineSimulated, boolean cloudAvailable) {
    }

    /**
     * Ошибка гибридного режима.
     *
     * <p>Код уходит в SSE-событие {@code agent_error}:
     * {@code HYBRID_BUSY} — прогон уже идёт, {@code HYBRID_FAILED} — сбой хода
     * или конфигурации. {@link #conflict()} соответствует HTTP 409.</p>
     */
    public static final class HybridException extends RuntimeException {

        public static final String CODE_BUSY = "HYBRID_BUSY";
        public static final String CODE_FAILED = "HYBRID_FAILED";

        private final String code;
        private final boolean conflict;

        public HybridException(String message) {
            this(message, CODE_FAILED, false, null);
        }

        public HybridException(String message, String code, boolean conflict,
                               Throwable cause) {
            super(message, cause);
            this.code = code == null || code.isBlank() ? CODE_FAILED : code;
            this.conflict = conflict;
        }

        /** Код для {@code agent_error}. */
        public String code() {
            return code;
        }

        /** Ошибка состояния: прогон уже идёт. */
        public boolean conflict() {
            return conflict;
        }

        public static HybridException conflict(String message) {
            return new HybridException(message, CODE_BUSY, true, null);
        }

        public static HybridException failed(String message) {
            return new HybridException(message, CODE_FAILED, false, null);
        }

        public static HybridException failed(String message, Throwable cause) {
            return new HybridException(message, CODE_FAILED, false, cause);
        }
    }
}
