package ru.pyshkov.huginn.web;

import ru.pyshkov.huginn.agent.AgentService;
import ru.pyshkov.huginn.agent.model.ModelSwitchService;
import ru.pyshkov.huginn.agent.rag.RagAnswer;
import ru.pyshkov.huginn.agent.rag.RagQuote;
import ru.pyshkov.huginn.agent.rag.RagSource;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;
import ru.pyshkov.huginn.agent.rag.SearchMode;
import ru.pyshkov.huginn.agent.rag.bench.Day29BenchException;
import ru.pyshkov.huginn.agent.rag.bench.Day29Config;
import ru.pyshkov.huginn.agent.rag.bench.Day29MemoryProbe;
import ru.pyshkov.huginn.agent.rag.bench.Day29ModelSwitch;
import ru.pyshkov.huginn.agent.rag.bench.Day29PromptBuilder;
import ru.pyshkov.huginn.agent.rag.bench.Day29Question;
import ru.pyshkov.huginn.agent.rag.bench.Day29QuestionLoader;
import ru.pyshkov.huginn.agent.rag.bench.Day29Recommender;
import ru.pyshkov.huginn.agent.rag.bench.Day29Report;
import ru.pyshkov.huginn.agent.rag.bench.Day29ReportStore;
import ru.pyshkov.huginn.agent.rag.bench.Day29Result;
import ru.pyshkov.huginn.agent.rag.bench.Day29Scorer;
import ru.pyshkov.huginn.agent.rag.bench.Day29Template;
import ru.pyshkov.huginn.agent.rag.bench.Day29Variant;
import ru.pyshkov.huginn.agent.rag.control.RagControlRetriever;
import ru.pyshkov.huginn.agent.rag.control.RagControlSchema;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.GenerationCancelledException;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.ProviderOptions;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.Usage;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Один активный прогон режима «Оптимизация локальной LLM» (День 29).
 *
 * <p>Прогон идёт в основном чате: пользователь присылает контрольный вопрос,
 * сервис переключает вариант, прогревает модель, ищет top-K, собирает
 * JSON-промпт, вызывает модель и сохраняет обычный ход «вопрос → ответ».
 * Одновременно разрешён только один прогон. Ошибка модели, сети или поиска
 * валит вариант и останавливает прогон; отмена пробрасывается наружу.</p>
 */
public class Day29Service {

    private static final String WARMUP_SYSTEM = "Ответь одним словом.";
    private static final String WARMUP_USER = "ping";
    private static final String PURPOSE = "day29";
    private static final String WARMUP_PURPOSE = "day29-warmup";

    private final Day29Config config;
    private final RagRuntime runtime;
    private final RagControlRetriever retriever;
    private final ModelPort model;
    private final Day29ModelSwitch models;
    private final Day29MemoryProbe memory;
    private final ConversationStore conversations;
    private final AgentService agentService;
    private final Day29ReportStore reports;
    private final String scenario;
    private final Day29QuestionLoader questionLoader = new Day29QuestionLoader();
    private final Day29PromptBuilder promptBuilder = new Day29PromptBuilder();
    private final Day29Scorer scorer = new Day29Scorer();
    private final Day29Recommender recommender = new Day29Recommender();
    private final Object lock = new Object();

    private volatile Run run;

    public Day29Service(Day29Config config, RagRuntime runtime,
                        RagControlRetriever retriever, ModelPort model,
                        Day29ModelSwitch models, Day29MemoryProbe memory,
                        ConversationStore conversations, AgentService agentService,
                        Day29ReportStore reports, String scenario) {
        if (config == null) {
            throw new IllegalArgumentException("Конфигурация Дня 29 обязательна");
        }
        if (runtime == null) {
            throw new IllegalArgumentException("RAG runtime обязателен");
        }
        if (retriever == null) {
            throw new IllegalArgumentException("RAG-поиск обязателен");
        }
        if (model == null) {
            throw new IllegalArgumentException("Модель обязательна");
        }
        if (models == null) {
            throw new IllegalArgumentException("Сервис переключения моделей обязателен");
        }
        if (memory == null) {
            throw new IllegalArgumentException("Замер памяти обязателен");
        }
        if (conversations == null) {
            throw new IllegalArgumentException("Хранилище сессий обязательно");
        }
        if (agentService == null) {
            throw new IllegalArgumentException("Сервис сохранения хода обязателен");
        }
        if (reports == null) {
            throw new IllegalArgumentException("Хранилище отчётов обязательно");
        }
        this.config = config;
        this.runtime = runtime;
        this.retriever = retriever;
        this.model = model;
        this.models = models;
        this.memory = memory;
        this.conversations = conversations;
        this.agentService = agentService;
        this.reports = reports;
        this.scenario = effectiveScenario(config, scenario);
    }

    /** Режим сейчас выполняет прогон. */
    public boolean active() {
        Run current = run;
        return current != null && Day29Report.RUNNING.equals(current.status);
    }

    /**
     * Начинает прогон.
     *
     * @param sessionId сессия основного чата
     * @return план вариантов и вопросов
     */
    public StartResponse start(String sessionId) {
        synchronized (lock) {
            requireUsableConfig();
            if (active()) {
                throw Day29Exception.conflict("Прогон уже идёт: " + run.runId);
            }
            if (run != null && run.generating) {
                throw Day29Exception.conflict(
                        "Предыдущий ход Дня 29 ещё завершается");
            }
            if (sessionId == null || sessionId.isBlank()) {
                throw new Day29Exception("sessionId обязателен");
            }
            String session = sessionId.strip();
            String availability = availabilityProblem();
            if (availability != null) {
                throw new Day29Exception("Режим недоступен: " + availability);
            }
            if (mode() != Mode.LOCAL) {
                throw new Day29Exception("Режим доступен только для локальной модели");
            }
            AgentSession stored = conversations.find(session).orElse(null);
            if (stored == null) {
                throw new Day29Exception("Сессия не найдена: " + session);
            }
            Day29Config.Scenario scenarioConfig = config.scenario(scenario);
            if (scenarioConfig == null) {
                throw new Day29Exception("Сценарий не найден: " + scenario);
            }
            List<Day29Question> questions;
            try {
                questions = questionLoader.load(Path.of(config.questionsPath()),
                        scenarioConfig.questionIds());
            } catch (RuntimeException e) {
                throw Day29Exception.failed("Не удалось прочитать вопросы: "
                        + message(e), e);
            }
            if (questions.isEmpty()) {
                throw new Day29Exception("Список вопросов пуст");
            }
            String modelsProblem = modelsProblem();
            if (modelsProblem != null) {
                throw new Day29Exception("Режим недоступен: " + modelsProblem);
            }

            Run fresh = new Run(UUID.randomUUID().toString(), scenario, session,
                    config.variants(), questions, config.topK(),
                    config.maxOutputTokens(), runtime.config().indexDb(),
                    runtime.config().strategy(), runtime.config().collection(),
                    Instant.now());
            fresh.originalModel = models.currentModel();
            fresh.originalNumCtx = models.currentNumCtx();
            fresh.originalKeepAlive = models.currentKeepAlive();
            run = fresh;
            try {
                unloadStartupModel();
                fresh.warmRam = 0;
                fresh.warmSize = 0;
                fresh.currentLoadMs = 0;
                prepareVariant(fresh, fresh.variants.get(0));
            } catch (RuntimeException e) {
                String problem = "Не удалось подготовить вариант "
                        + fresh.variants.get(0).id() + ": " + message(e);
                fresh.variantErrors.put(fresh.variants.get(0).id(), problem);
                failRun(fresh, problem);
                throw Day29Exception.failed(problem, e);
            }
            writePartial(fresh, Day29Report.RUNNING, null);
            return new StartResponse(fresh.runId, fresh.scenario,
                    List.copyOf(fresh.variants), List.copyOf(fresh.plan),
                    fresh.questions.size());
        }
    }

    /**
     * Останавливает прогон, пишет partial и восстанавливает исходную модель.
     *
     * @return статус и путь partial-отчёта
     */
    public StopResponse stop() {
        synchronized (lock) {
            if (!active()) {
                throw Day29Exception.conflict("Активного прогона нет");
            }
            Run current = run;
            String error = "Остановлено пользователем";
            current.status = Day29Report.STOPPED;
            current.error = error;
            Day29Report report = partialReport(current, Day29Report.STOPPED, error);
            writeReportQuietly(current, report);
            restoreWhenIdle(current);
            return new StopResponse(Day29Report.STOPPED, resultsPath(current));
        }
    }

    /** Статус режима для UI; сетевые проверки только когда прогон не идёт. */
    public Status status() {
        Run current = run;
        boolean runActive = current != null
                && Day29Report.RUNNING.equals(current.status);
        String problem = null;
        if (!config.configured()) {
            problem = config.problem();
        } else if (!config.enabled()) {
            problem = "Режим оптимизации локальной LLM выключен в "
                    + "config/day29/rag-bench.json";
        } else if (mode() != Mode.LOCAL) {
            problem = "Режим доступен только в локальном режиме";
        } else if (!runActive) {
            problem = availabilityProblem();
            if (problem == null) {
                problem = modelsProblem();
            }
        }
        int variantCount = config.variants().size();
        int variantIndex = 0;
        int questionIndex = 0;
        int questionCount = questionCount(current);
        String state = current == null ? "idle" : current.status;
        if (current != null && !current.plan.isEmpty()) {
            Position position = current.position();
            variantIndex = position.variantIndex();
            questionIndex = position.questionIndex();
        }
        return new Status(problem == null, problem, current == null
                ? scenario : current.scenario, runActive, variantIndex, variantCount,
                questionIndex, questionCount, state);
    }

    /**
     * Выполняет один ход прогона: переключение/прогрев, поиск, промпт, вызов
     * модели, проверка, события, сохранение хода и переход к следующему вопросу.
     *
     * @param sessionId сессия прогона
     * @param content   текст контрольного вопроса
     * @param sink      приёмник SSE-событий
     * @param tracker   потребитель событий модели для проверки отмены
     * @return очищенный ответ ассистента
     */
    public String answerTurn(String sessionId, String content, EventSink sink,
                             Consumer<AgentEvent> tracker) {
        TurnPlan plan = beginTurn(sessionId, content);
        return execute(plan, sink, tracker);
    }

    /** Проверяет режим/сессию/вопрос и готовит команду модели. */
    private TurnPlan beginTurn(String sessionId, String content) {
        synchronized (lock) {
            Run current = run;
            if (current == null || !Day29Report.RUNNING.equals(current.status)) {
                throw Day29Exception.sequence("Прогон уже не активен");
            }
            if (!current.sessionId.equals(sessionId)) {
                String error = "DAY29: запрос пришёл из чужой сессии: " + sessionId;
                stopQuietly(current, error);
                throw Day29Exception.sequence(error);
            }
            if (current.nextIndex >= current.plan.size()) {
                String error = "DAY29: план прогона исчерпан";
                stopQuietly(current, error);
                throw Day29Exception.sequence(error);
            }
            PlanEntry entry = current.plan.get(current.nextIndex);
            String expected = entry.questionText() == null
                    ? "" : entry.questionText().strip();
            String actual = content == null ? "" : content.strip();
            if (!expected.equals(actual)) {
                String error = "DAY29: нарушен порядок вопросов. Ожидался вопрос "
                        + entry.questionId() + ": «" + expected + "»";
                stopQuietly(current, error);
                throw Day29Exception.sequence(error);
            }
            Day29Variant variant = current.variants.get(entry.variantIndex());
            try {
                prepareVariant(current, variant);
            } catch (RuntimeException e) {
                String error = "DAY29: вариант " + variant.id()
                        + " не подготовлен: " + message(e);
                current.variantErrors.put(variant.id(), error);
                failRun(current, error);
                throw Day29Exception.failed(error, e);
            }
            List<ScoredChunk> retrieved;
            try {
                retrieved = retrieve(entry.questionText());
            } catch (RuntimeException e) {
                String error = "DAY29: поиск не удался: " + message(e);
                current.variantErrors.put(variant.id(), error);
                failRun(current, error);
                throw Day29Exception.failed(error, e);
            }
            Day29Template template = config.template(variant.template());
            if (template == null) {
                String error = "DAY29: неизвестный шаблон " + variant.template();
                current.variantErrors.put(variant.id(), error);
                failRun(current, error);
                throw Day29Exception.failed(error, null);
            }
            Day29PromptBuilder.Prompt prompt = promptBuilder.build(template, retrieved,
                    variant.numCtx(), config.maxOutputTokens());
            ChatCommand command = command(current, entry, variant, prompt);
            Day29Question question = current.questions.get(entry.questionIndex());
            return new TurnPlan(current, entry, question, variant, prompt, retrieved,
                    command);
        }
    }

    private String execute(TurnPlan plan, EventSink sink, Consumer<AgentEvent> tracker) {
        Run current = plan.run;
        if (!Day29Report.RUNNING.equals(current.status)) {
            throw new GenerationCancelledException("user");
        }
        emitOrAbort(current, sink, "rag_context", ragPayload(plan));
        if (!Day29Report.RUNNING.equals(current.status)) {
            // Прогон остановили между beginTurn и вызовом модели.
            throw new GenerationCancelledException("user");
        }
        long started = System.nanoTime();
        long[] firstTokenAt = {0L};
        Usage[] eventUsage = {null};
        ChatResult result;
        current.generating = true;
        try {
            result = model.chat(plan.command, event -> {
                if (!Day29Report.RUNNING.equals(current.status)) {
                    throw new GenerationCancelledException("user");
                }
                if (event instanceof AgentEvent.ModelDelta && firstTokenAt[0] == 0) {
                    firstTokenAt[0] = System.nanoTime();
                }
                if (event instanceof AgentEvent.UsageUpdated updated) {
                    eventUsage[0] = updated.usage();
                }
                tracker.accept(event);
            });
        } catch (GenerationCancelledException e) {
            abort("cancelled");
            throw e;
        } catch (RuntimeException e) {
            String error = "DAY29: модель не ответила на вопрос "
                    + plan.entry.questionId() + ": " + message(e);
            Day29Result failed = failedResult(plan, error, started, firstTokenAt[0]);
            failWithResult(plan, failed, error);
            throw Day29Exception.failed(error, e);
        } finally {
            current.generating = false;
            if (!Day29Report.RUNNING.equals(current.status)) {
                // Остановку во время генерации отложили: делегат меняем только
                // после возврата из model.chat.
                restore(current);
            }
        }
        if (result == null) {
            String error = "DAY29: модель вернула null на вопрос "
                    + plan.entry.questionId();
            Day29Result failed = failedResult(plan, error, started, firstTokenAt[0]);
            failWithResult(plan, failed, error);
            throw Day29Exception.failed(error, null);
        }
        if (!Day29Report.RUNNING.equals(current.status)) {
            // Остановили, пока модель отвечала: ответ уже не нужен.
            throw new GenerationCancelledException("user");
        }

        String raw = result.content() == null ? "" : result.content();
        Usage usage = result.usage() != null ? result.usage() : eventUsage[0];
        ModelMetrics metrics = result.metrics() != null
                ? result.metrics()
                : (usage == null ? null : usage.metrics());
        Day29Scorer.Score score = scorer.score(raw, plan.prompt.chunks(),
                plan.question.facts());
        RagAnswer evidence = evidence(score, plan.prompt.chunks());
        String display = evidence.answer();
        int promptTokens = promptTokens(metrics, usage, plan.command);
        int completionTokens = completionTokens(metrics, usage);
        long firstTokenMs = firstTokenMs(firstTokenAt[0], started, metrics);
        double tokensPerSecond = tokensPerSecond(usage, metrics, completionTokens);
        long latencyMs = Math.max(0, (System.nanoTime() - started) / 1_000_000);
        Day29MemoryProbe.Measurement measured = memory.measure(plan.variant.model());
        long ramBytes = Math.max(measured.ramBytes(), current.warmRam);
        long sizeBytes = Math.max(measured.sizeBytes(), current.warmSize);
        long loadMs = current.currentLoadMs > 0
                ? current.currentLoadMs
                : (metrics == null ? 0 : Math.max(0, metrics.loadMs()));
        Day29Result answer = new Day29Result(plan.variant.id(),
                plan.entry.questionId(), plan.entry.questionIndex(), score.correct(),
                score.contentCorrect(), score.valid(), score.refused(), display,
                promptTokens,
                completionTokens, ramBytes, sizeBytes, loadMs,
                firstTokenMs, tokensPerSecond, latencyMs, plan.prompt.includedChunks(),
                plan.retrieved.size(), plan.prompt.truncated(), null,
                score.errors());

        emitOrAbort(current, sink, "rag_evidence", evidence);
        emitOrAbort(current, sink, "model_delta", Map.of("text", display));
        emitOrAbort(current, sink, "usage", usagePayload(usage, metrics, promptTokens,
                completionTokens, tokensPerSecond, firstTokenMs, latencyMs));
        Usage historyUsage = historyUsage(usage, metrics, plan.variant, promptTokens,
                completionTokens, firstTokenMs, latencyMs, measured, loadMs);
        completeTurn(plan, answer, display, historyUsage);
        emitOrAbort(current, sink, "final", Map.of("content", display,
                "model", plan.variant.model()));
        return display;
    }

    private void completeTurn(TurnPlan plan, Day29Result answer, String display,
                              Usage historyUsage) {
        synchronized (lock) {
            Run current = plan.run;
            if (run != current || !Day29Report.RUNNING.equals(current.status)) {
                throw new GenerationCancelledException("user");
            }
            current.results.add(answer);
            current.nextIndex++;
            try {
                agentService.saveDay29Turn(current.sessionId,
                        plan.entry.questionText(), display, historyUsage);
            } catch (RuntimeException e) {
                String error = "DAY29: не удалось сохранить ход: " + message(e);
                current.variantErrors.put(answer.variantId(), error);
                failRun(current, error);
                throw Day29Exception.failed(error, e);
            }
            if (current.nextIndex >= current.plan.size()) {
                finishRun(current);
            } else {
                current.status = Day29Report.RUNNING;
                writePartial(current, Day29Report.RUNNING, null);
            }
        }
    }

    private void finishRun(Run current) {
        List<Day29Report.Summary> summaries = summaries(current);
        Day29Report report = baseReport(current)
                .withResults(List.copyOf(current.results), summaries)
                .withFinished(Instant.now().toString())
                .withStatus(Day29Report.COMPLETED, null);
        if (Day29Config.SCENARIO_FULL.equals(current.scenario)) {
            Day29Report.Recommendation recommendation =
                    recommender.recommend(summaries);
            Day29Report.MemoryChoice choice = recommender.memoryChoice(summaries,
                    config.memoryBudgetBytes());
            report = report.withRecommendation(recommendation, choice);
        }
        try {
            saveReport(current, report);
            if (Day29Config.SCENARIO_FULL.equals(current.scenario)) {
                Day29Config.Scenario scenarioConfig = config.scenario(current.scenario);
                if (scenarioConfig != null && scenarioConfig.selectedPath() != null) {
                    Day29Recommender.Selected selected = recommender.selected(report);
                    if (selected != null) {
                        reports.saveValue(selected,
                                Path.of(scenarioConfig.selectedPath()));
                    }
                }
            }
        } catch (RuntimeException e) {
            current.status = Day29Report.FAILED;
            current.error = "DAY29: не удалось записать отчёт: " + message(e);
            writePartialQuietly(current, Day29Report.FAILED, current.error);
            restore(current);
            throw Day29Exception.failed(current.error, e);
        }
        restore(current);
        current.status = Day29Report.COMPLETED;
        current.error = null;
    }

    /** Внутренняя остановка с partial: нарушение порядка, чужая сессия. */
    private void stopQuietly(Run current, String error) {
        current.status = Day29Report.STOPPED;
        current.error = error;
        writePartialQuietly(current, Day29Report.STOPPED, error);
        restoreWhenIdle(current);
    }

    /** Сбой прогона: failed, partial, восстановление исходной модели. */
    private void failRun(Run current, String error) {
        if (current == null || !Day29Report.RUNNING.equals(current.status)) {
            return;
        }
        current.status = Day29Report.FAILED;
        current.error = error;
        writePartialQuietly(current, Day29Report.FAILED, error);
        restoreWhenIdle(current);
    }

    private void failWithResult(TurnPlan plan, Day29Result result, String error) {
        synchronized (lock) {
            Run current = plan.run;
            if (run != current || !Day29Report.RUNNING.equals(current.status)) {
                return;
            }
            current.results.add(result);
            current.variantErrors.put(result.variantId(), error);
            failRun(current, error);
        }
    }

    /** Отмена: partial со статусом stopped, восстановление модели, rethrow. */
    public void abort(String reason) {
        synchronized (lock) {
            Run current = run;
            if (current == null || !Day29Report.RUNNING.equals(current.status)) {
                return;
            }
            String error = "Прогон остановлен: " + (reason == null ? "cancelled" : reason);
            current.status = Day29Report.STOPPED;
            current.error = error;
            writePartialQuietly(current, Day29Report.STOPPED, error);
            restore(current);
        }
    }

    /**
     * Готовит вариант: выгружает предыдущую модель, переключает делегат и
     * прогревает новую модель.
     *
     * <p>Перед сменой варианта предыдущая модель явно выгружается
     * ({@code keep_alive=0}); иначе KV-кэш и RAM переходят на следующий вариант,
     * особенно когда у v6/v7 одна модель и окно. Выгрузка и прогрев обязательны
     * и для смены только шаблона. Если выгрузить не удалось, вариант считается
     * failed — продолжать с загрязнённой RAM нельзя.</p>
     */
    private void prepareVariant(Run current, Day29Variant variant) {
        Day29Variant active = current.currentVariant;
        if (active != null && active.id().equals(variant.id())) {
            current.currentVariant = variant;
            return;
        }
        if (active != null) {
            unload(active.model());
        }
        // Новый вариант: замеры RAM/размера/загрузки не должны переходить
        // на другую модель или другое окно контекста.
        current.warmRam = 0;
        current.warmSize = 0;
        current.currentLoadMs = 0;
        ModelSwitchService.SwitchResult switched = models.switchTo(variant.model(),
                variant.numCtx(), config.keepAlive());
        if (switched != null && switched.loadMs() > 0) {
            current.currentLoadMs = switched.loadMs();
        }
        warmUp(current, variant);
        current.currentVariant = variant;
    }

    /**
     * Выгружает модель, загруженную до старта прогона (предыдущий прогрев или
     * другой запуск), чтобы её KV/веса не попали в пик первого варианта.
     */
    private void unloadStartupModel() {
        String loaded = models.currentModel();
        if (loaded == null || loaded.isBlank()) {
            return;
        }
        Day29MemoryProbe.Measurement measured = memory.measure(loaded);
        if (!measured.loaded()) {
            return;
        }
        unload(loaded);
    }

    /** Явно выгружает модель и ждёт исчезновения из /api/ps. */
    private void unload(String loadedModel) {
        ChatCommand command = new ChatCommand(List.of(
                new AgentMessage("day29-unload-system", Role.SYSTEM, WARMUP_SYSTEM,
                        List.of(), null, null, null, Instant.now()),
                new AgentMessage("day29-unload-user", Role.USER, WARMUP_USER,
                        List.of(), null, null, null, Instant.now())),
                List.of(), 0.0, 1, false, List.of(), "day29-unload",
                new ProviderOptions(null, "0", null));
        try {
            model.chat(command);
        } catch (RuntimeException e) {
            throw new IllegalStateException("Не удалось выгрузить модель "
                    + loadedModel + ": " + message(e), e);
        }
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            Day29MemoryProbe.Measurement measured = memory.measure(loadedModel);
            if (!measured.loaded()) {
                return;
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Ожидание выгрузки модели "
                        + loadedModel + " прервано", e);
            }
        }
        throw new IllegalStateException("Модель " + loadedModel
                + " не выгрузилась за 5 с");
    }

    private void warmUp(Run current, Day29Variant variant) {
        ChatCommand command = new ChatCommand(List.of(
                new AgentMessage("day29-warm-system", Role.SYSTEM, WARMUP_SYSTEM,
                        List.of(), null, null, null, Instant.now()),
                new AgentMessage("day29-warm-user", Role.USER, WARMUP_USER,
                        List.of(), null, null, null, Instant.now())),
                List.of(), 0.0, 1, false, List.of(), WARMUP_PURPOSE,
                new ProviderOptions(variant.numCtx(), config.keepAlive(), null));
        ChatResult result = model.chat(command);
        if (result == null) {
            throw new IllegalStateException("прогрев вернул null");
        }
        if (result.metrics() != null && result.metrics().loadMs() > 0) {
            current.currentLoadMs = result.metrics().loadMs();
        }
        Day29MemoryProbe.Measurement warmed = memory.measure(variant.model());
        current.warmRam = Math.max(current.warmRam, warmed.ramBytes());
        current.warmSize = Math.max(current.warmSize, warmed.sizeBytes());
    }

    private List<ScoredChunk> retrieve(String question) {
        float[] vector = retriever.embed(question);
        if (vector == null || vector.length == 0) {
            throw new IllegalStateException("поиск вернул пустой вектор вопроса");
        }
        List<ScoredChunk> found = retriever.search(vector, runtime.config().collection(),
                config.topK());
        List<ScoredChunk> limited = new ArrayList<>(config.topK());
        if (found != null) {
            for (ScoredChunk chunk : found) {
                if (chunk != null && limited.size() < config.topK()) {
                    limited.add(chunk);
                }
            }
        }
        return List.copyOf(limited);
    }

    private ChatCommand command(Run current, PlanEntry entry, Day29Variant variant,
                                Day29PromptBuilder.Prompt prompt) {
        String suffix = current.runId + "-" + entry.index();
        return new ChatCommand(List.of(
                new AgentMessage("day29-system-" + suffix, Role.SYSTEM, prompt.text(),
                        List.of(), null, null, null, Instant.now()),
                new AgentMessage("day29-user-" + suffix, Role.USER,
                        entry.questionText(), List.of(), null, null, null, Instant.now())),
                List.of(), 0.0, config.maxOutputTokens(), true, List.of(), PURPOSE,
                new ProviderOptions(variant.numCtx(), config.keepAlive(), "json"));
    }

    /**
     * Payload {@code rag_context} как у обычного RAG-хода.
     *
     * <p>День 29 использует только векторный top-K без порога, лексики и
     * переформулировки. Режим {@code vector}, нулевой порог и явная статистика
     * не дают UI нарисовать ложный «отказ по порогу», когда фрагменты есть.</p>
     */
    private static Map<String, Object> ragPayload(TurnPlan plan) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mode", SearchMode.VECTOR.id());
        payload.put("strategy", plan.run.strategy);
        payload.put("collection", plan.run.collection);
        payload.put("threshold", 0.0);
        payload.put("topK", plan.run.topK);
        payload.put("retrieveTopK", plan.run.topK);
        payload.put("query", plan.entry.questionText());
        payload.put("original", plan.entry.questionText());
        payload.put("memoryOnly", false);
        int found = plan.retrieved.size();
        int context = plan.prompt.includedChunks();
        int dropped = Math.max(0, found - context);
        List<Map<String, Object>> chunks = new ArrayList<>(context);
        for (ScoredChunk chunk : plan.prompt.chunks()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("chunkId", chunk.chunkId());
            item.put("title", chunk.title());
            item.put("section", chunk.section());
            item.put("source", chunk.source());
            item.put("score", chunk.score());
            item.put("text", chunk.text());
            chunks.add(item);
        }
        payload.put("chunks", chunks);
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("vectorFound", found);
        stats.put("vectorPassed", found);
        stats.put("vectorDropped", dropped);
        stats.put("lexicalFound", 0);
        stats.put("fused", found);
        stats.put("context", context);
        payload.put("stats", stats);
        return payload;
    }

    private static Map<String, Object> usagePayload(Usage usage, ModelMetrics metrics,
                                                    int promptTokens, int completionTokens,
                                                    double tokensPerSecond,
                                                    long firstTokenMs, long latencyMs) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("promptTokens", promptTokens);
        payload.put("completionTokens", completionTokens);
        payload.put("totalTokens", promptTokens + completionTokens);
        payload.put("durationMs", latencyMs);
        payload.put("tokensPerSecond", tokensPerSecond);
        payload.put("cachedTokens", usage == null ? null : usage.cachedTokens());
        payload.put("model", metrics == null ? null : metrics.model());
        payload.put("loadMs", metrics == null ? null : metrics.loadMs());
        payload.put("firstTokenMs", firstTokenMs);
        payload.put("promptEvalMs", metrics == null ? null : metrics.promptEvalMs());
        payload.put("evalMs", metrics == null ? null : metrics.evalMs());
        payload.put("numCtx", metrics == null ? null : metrics.numCtx());
        payload.put("keepAlive", metrics == null ? null : metrics.keepAlive());
        return payload;
    }

    private static Usage historyUsage(Usage usage, ModelMetrics metrics,
                                      Day29Variant variant, int promptTokens,
                                      int completionTokens, long firstTokenMs,
                                      long latencyMs,
                                      Day29MemoryProbe.Measurement measured,
                                      long loadMs) {
        ModelMetrics effective = metrics != null ? metrics
                : new ModelMetrics(loadMs, 0, 0, latencyMs, firstTokenMs,
                promptTokens, completionTokens, variant.numCtx(), variant.model(),
                null, measured.sizeBytes());
        return new Usage(promptTokens, completionTokens,
                usage == null ? null : usage.cachedTokens(), latencyMs, effective);
    }

    private static int promptTokens(ModelMetrics metrics, Usage usage,
                                    ChatCommand command) {
        if (metrics != null && metrics.promptEvalCount() > 0) {
            return metrics.promptEvalCount();
        }
        if (usage != null && usage.promptTokens() != null && usage.promptTokens() > 0) {
            return usage.promptTokens();
        }
        int chars = 0;
        for (AgentMessage message : command.messages()) {
            chars += message.content() == null ? 0 : message.content().length();
        }
        return Math.max(1, chars / 3);
    }

    private static int completionTokens(ModelMetrics metrics, Usage usage) {
        if (metrics != null && metrics.evalCount() > 0) {
            return metrics.evalCount();
        }
        if (usage != null && usage.completionTokens() != null
                && usage.completionTokens() > 0) {
            return usage.completionTokens();
        }
        return 0;
    }

    private static long firstTokenMs(long firstTokenAt, long started,
                                     ModelMetrics metrics) {
        if (firstTokenAt > 0) {
            return Math.max(1, (firstTokenAt - started) / 1_000_000);
        }
        return metrics == null ? 0 : Math.max(0, metrics.firstTokenMs());
    }

    private static double tokensPerSecond(Usage usage, ModelMetrics metrics,
                                          int completionTokens) {
        if (usage != null && usage.tokensPerSecond() != null) {
            return Math.max(0.0, usage.tokensPerSecond());
        }
        if (metrics != null && metrics.evalMs() > 0 && completionTokens > 0) {
            return Math.round(completionTokens * 10000.0 / metrics.evalMs()) / 10.0;
        }
        return 0.0;
    }

    /**
     * Строит evidence напрямую из результата строгой схемы.
     *
     * <p>{@link RagControlSchema} уже проверил источники и дословность цитат,
     * поэтому повторный разбор текста не нужен: в чат и {@code rag_evidence}
     * уходит только чистый {@code answer} без служебных блоков. Для
     * невалидного ответа источники и цитаты остаются пустыми, а причина
     * попадает в {@code parseError}.</p>
     */
    private static RagAnswer evidence(Day29Scorer.Score score,
                                      List<ScoredChunk> chunks) {
        String answer = score.answer();
        if (!score.valid() && answer.isBlank()) {
            answer = "Модель не вернула разборчивый ответ.";
        }
        List<RagSource> sources = new ArrayList<>(score.sources().size());
        Map<Integer, RagSource> byNumber = new LinkedHashMap<>();
        for (RagControlSchema.Source source : score.sources()) {
            RagSource built = new RagSource(source.n(), source.source(),
                    source.section(), source.chunkId(), 0.0, "");
            sources.add(built);
            byNumber.putIfAbsent(source.n(), built);
        }
        List<RagQuote> quotes = new ArrayList<>(score.citations().size());
        for (RagControlSchema.Quote citation : score.citations()) {
            RagSource source = byNumber.get(citation.n());
            String sourceName = source == null ? "" : source.source();
            String section = source == null ? "" : source.section();
            String chunkId = source == null ? "" : source.chunkId();
            if (source == null) {
                ScoredChunk chunk = chunk(chunks, citation.n());
                if (chunk != null) {
                    sourceName = chunk.source() == null ? "" : chunk.source();
                    section = chunk.section() == null ? "" : chunk.section();
                    chunkId = chunk.chunkId() == null ? "" : chunk.chunkId();
                }
            }
            quotes.add(new RagQuote(citation.n(), citation.quote(), citation.n(),
                    sourceName, section, chunkId, true, ""));
        }
        String parseError = score.valid() ? "" : String.join("; ", score.errors());
        return new RagAnswer(answer, score.refused(),
                score.refused() ? "no-answer" : "", sources, quotes,
                quotes.size(), 0, !sources.isEmpty(), !quotes.isEmpty(), parseError);
    }

    private static ScoredChunk chunk(List<ScoredChunk> chunks, int number) {
        if (chunks == null || number < 1 || number > chunks.size()) {
            return null;
        }
        return chunks.get(number - 1);
    }

    private Day29Result failedResult(TurnPlan plan, String error, long started,
                                     long firstTokenAt) {
        long latencyMs = Math.max(0, (System.nanoTime() - started) / 1_000_000);
        long firstTokenMs = firstTokenAt == 0 ? 0
                : Math.max(1, (firstTokenAt - started) / 1_000_000);
        return new Day29Result(plan.variant.id(), plan.entry.questionId(),
                plan.entry.questionIndex(), false, false, false, false, "", 0, 0, 0,
                0, currentLoadMs(plan.run), firstTokenMs, 0.0, latencyMs,
                plan.prompt.includedChunks(), plan.retrieved.size(),
                plan.prompt.truncated(), error, List.of());
    }

    private static long currentLoadMs(Run current) {
        return current == null ? 0 : current.currentLoadMs;
    }

    private void requireUsableConfig() {
        if (!config.configured()) {
            throw new Day29Exception(config.problem());
        }
        if (!config.enabled()) {
            throw new Day29Exception("Режим оптимизации локальной LLM выключен");
        }
        if (config.variants().size() != Day29Config.REQUIRED_VARIANTS) {
            throw new Day29Exception("В матрице должно быть "
                    + Day29Config.REQUIRED_VARIANTS + " вариантов");
        }
        if (runtime.service() == null) {
            throw new Day29Exception("RAG-поиск недоступен: "
                    + runtime.config().disabledReason());
        }
    }

    /**
     * Проверка готовности RAG. Вынесена отдельно, чтобы self-test мог не ходить
     * в Qdrant/Ollama.
     */
    protected String availabilityProblem() {
        try {
            RagStatusService.Status status = runtime.status();
            return status.available() ? null
                    : (status.reason() == null ? "RAG недоступен" : status.reason());
        } catch (RuntimeException e) {
            return "RAG-статус недоступен: " + message(e);
        }
    }

    private String modelsProblem() {
        List<ModelSwitchService.LocalModel> installed;
        try {
            installed = models.listLocalModels();
        } catch (RuntimeException e) {
            return "Ollama недоступна: " + message(e);
        }
        if (installed == null || installed.isEmpty()) {
            return "Ollama не вернула ни одной модели";
        }
        Set<String> names = new LinkedHashSet<>();
        for (ModelSwitchService.LocalModel item : installed) {
            if (item != null && item.name() != null) {
                names.add(item.name());
            }
        }
        List<String> missing = new ArrayList<>();
        for (Day29Variant variant : config.variants()) {
            if (!names.contains(variant.model()) && !missing.contains(variant.model())) {
                missing.add(variant.model());
            }
        }
        return missing.isEmpty() ? null : "Не установлены модели: "
                + String.join(", ", missing);
    }

    private Mode mode() {
        try {
            return model.descriptor().mode();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private int questionCount(Run current) {
        if (current != null) {
            return current.questions.size();
        }
        Day29Config.Scenario scenarioConfig = config.scenario(scenario);
        if (scenarioConfig != null && scenarioConfig.questionIds() != null) {
            return scenarioConfig.questionIds().size();
        }
        return config.questionCount();
    }

    private List<Day29Report.Summary> summaries(Run current) {
        List<Day29Report.Summary> summaries = new ArrayList<>(current.variants.size());
        for (Day29Variant variant : current.variants) {
            List<Day29Result> results = new ArrayList<>();
            for (Day29Result result : current.results) {
                if (result.variantId().equals(variant.id())) {
                    results.add(result);
                }
            }
            summaries.add(Day29Report.Summary.of(variant, results,
                    current.variantErrors.get(variant.id())));
        }
        return List.copyOf(summaries);
    }

    private Day29Report baseReport(Run current) {
        return new Day29Report(Day29Report.VERSION, current.scenario,
                Day29Report.RUNNING, current.startedAt.toString(), null,
                current.indexDb, current.strategy, current.topK,
                current.maxOutputTokens, config.questionsPath(), current.variants,
                List.of(), List.of(), null, null, null);
    }

    private Day29Report partialReport(Run current, String status, String error) {
        return baseReport(current)
                .withResults(List.copyOf(current.results), summaries(current))
                .withFinished(Instant.now().toString())
                .withStatus(status, error);
    }

    private void writePartial(Run current, String status, String error) {
        if (Day29Report.RUNNING.equals(status)) {
            Day29Report report = baseReport(current)
                    .withResults(List.copyOf(current.results), summaries(current))
                    .withStatus(status, error);
            writeReportQuietly(current, report);
            return;
        }
        writeReportQuietly(current, partialReport(current, status, error));
    }

    private void writePartialQuietly(Run current, String status, String error) {
        writePartial(current, status, error);
    }

    private void writeReportQuietly(Run current, Day29Report report) {
        try {
            saveReport(current, report);
        } catch (RuntimeException ignored) {
            // Partial-запись не должна маскировать исходную причину остановки.
        }
    }

    private void saveReport(Run current, Day29Report report) {
        Day29Config.Scenario scenarioConfig = config.scenario(current.scenario);
        if (scenarioConfig == null || scenarioConfig.resultsPath().isBlank()) {
            throw new Day29BenchException("Не задан путь отчёта сценария "
                    + current.scenario);
        }
        reports.save(report, Path.of(scenarioConfig.resultsPath()));
    }

    private String resultsPath(Run current) {
        Day29Config.Scenario scenarioConfig = config.scenario(current.scenario);
        return scenarioConfig == null ? "" : scenarioConfig.resultsPath();
    }

    /** Восстанавливает модель, только если генерация уже не идёт. */
    private void restoreWhenIdle(Run current) {
        if (current != null && current.generating) {
            return;
        }
        restore(current);
    }

    private void restore(Run current) {
        if (current == null || current.restored) {
            return;
        }
        current.restored = true;
        String original = current.originalModel;
        if (original == null || original.isBlank()) {
            return;
        }
        try {
            models.switchTo(original,
                    current.originalNumCtx > 0 ? current.originalNumCtx : null,
                    current.originalKeepAlive);
        } catch (RuntimeException ignored) {
            // Восстановление не должно маскировать завершение прогона.
        }
    }

    private void emitOrAbort(Run current, EventSink sink, String name, Object payload) {
        try {
            sink.send(name, payload);
        } catch (GenerationCancelledException e) {
            abort(e.reason());
            throw e;
        } catch (IOException e) {
            abort("client");
            throw new GenerationCancelledException("client", e);
        }
    }

    private static String effectiveScenario(Day29Config config, String requested) {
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

    /** План, вопрос и подготовленная команда одного хода. */
    private record TurnPlan(Run run, PlanEntry entry, Day29Question question,
                            Day29Variant variant, Day29PromptBuilder.Prompt prompt,
                            List<ScoredChunk> retrieved, ChatCommand command) {
    }

    /** Состояние активного прогона. */
    private static final class Run {
        private final String runId;
        private final String scenario;
        private final String sessionId;
        private final List<Day29Variant> variants;
        private final List<Day29Question> questions;
        private final List<PlanEntry> plan;
        private final int topK;
        private final int maxOutputTokens;
        private final String indexDb;
        private final String strategy;
        private final String collection;
        private final Instant startedAt;
        private final List<Day29Result> results = new ArrayList<>();
        private final Map<String, String> variantErrors = new LinkedHashMap<>();
        private volatile int nextIndex;
        private Day29Variant currentVariant;
        private long currentLoadMs;
        private long warmRam;
        private long warmSize;
        private String originalModel;
        private int originalNumCtx;
        private String originalKeepAlive;
        private volatile boolean restored;
        private volatile String status = Day29Report.RUNNING;
        private volatile String error;
        /** Идёт вызов model.chat: делегат нельзя менять до возврата. */
        private volatile boolean generating;

        private Run(String runId, String scenario, String sessionId,
                    List<Day29Variant> variants, List<Day29Question> questions,
                    int topK, int maxOutputTokens, String indexDb, String strategy,
                    String collection, Instant startedAt) {
            this.runId = runId;
            this.scenario = scenario;
            this.sessionId = sessionId;
            this.variants = List.copyOf(variants);
            this.questions = List.copyOf(questions);
            this.plan = buildPlan(this.variants, this.questions);
            this.topK = topK;
            this.maxOutputTokens = maxOutputTokens;
            this.indexDb = indexDb == null ? "" : indexDb;
            this.strategy = strategy == null ? "" : strategy;
            this.collection = collection == null ? "" : collection;
            this.startedAt = startedAt;
        }

        private static List<PlanEntry> buildPlan(List<Day29Variant> variants,
                                                 List<Day29Question> questions) {
            List<PlanEntry> plan = new ArrayList<>(variants.size() * questions.size());
            int index = 0;
            for (int variantIndex = 0; variantIndex < variants.size(); variantIndex++) {
                Day29Variant variant = variants.get(variantIndex);
                for (int questionIndex = 0; questionIndex < questions.size();
                     questionIndex++) {
                    Day29Question question = questions.get(questionIndex);
                    plan.add(new PlanEntry(index++, variantIndex, questionIndex,
                            variant.id(), variant.label(), question.id(),
                            question.question()));
                }
            }
            return List.copyOf(plan);
        }

        private Position position() {
            if (plan.isEmpty()) {
                return new Position(0, 0);
            }
            int index = Math.min(nextIndex, plan.size() - 1);
            PlanEntry entry = plan.get(index);
            return new Position(entry.variantIndex(), entry.questionIndex());
        }
    }

    private record Position(int variantIndex, int questionIndex) {
    }

    /** Статус режима. */
    public record Status(boolean available, String problem, String scenario,
                         boolean active, int variantIndex, int variantCount,
                         int questionIndex, int questionCount, String status) {
        public Status {
            problem = problem == null || problem.isBlank() ? null : problem;
            scenario = scenario == null ? "" : scenario;
            status = status == null ? "idle" : status;
        }
    }

    /** Ответ start. */
    public record StartResponse(String runId, String scenario,
                                List<Day29Variant> variants, List<PlanEntry> plan,
                                int questionCount) {
        public StartResponse {
            variants = variants == null ? List.of() : List.copyOf(variants);
            plan = plan == null ? List.of() : List.copyOf(plan);
        }
    }

    /** Один пункт плана: вариант × вопрос. */
    public record PlanEntry(int index, int variantIndex, int questionIndex,
                            String variantId, String variantLabel, String questionId,
                            String questionText) {
    }

    /** Ответ stop. */
    public record StopResponse(String status, String resultsPath) {
    }
}
