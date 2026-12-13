package ru.pyshkov.huginn.web;

import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.rag.control.RagControlConfig;
import ru.pyshkov.huginn.agent.rag.control.RagControlException;
import ru.pyshkov.huginn.agent.rag.control.RagControlQuestion;
import ru.pyshkov.huginn.agent.rag.control.RagControlQuestionLoader;
import ru.pyshkov.huginn.agent.rag.control.RagControlQuestions;
import ru.pyshkov.huginn.agent.rag.control.RagControlReport;
import ru.pyshkov.huginn.agent.rag.control.RagControlReportStore;
import ru.pyshkov.huginn.agent.rag.control.RagControlResult;
import ru.pyshkov.huginn.agent.rag.control.RagControlRetriever;
import ru.pyshkov.huginn.agent.rag.control.RagControlRunner;
import ru.pyshkov.huginn.agent.rag.control.RagControlTrap;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Один активный контрольный прогон Дня 28: start → ask × N → finish.
 *
 * <p>Сервис stateless по отношению к чатам: он не использует
 * {@code AgentService}, сессии и историю диалога. Одновременно разрешён только
 * один прогон; дубли, неверный порядок и неполный finish дают конфликт.
 * Локальный и облачный запуски различаются только ролью модели и путём
 * отчёта.</p>
 */
public class RagControlService {

    private final RagControlConfig config;
    private final ModelPort model;
    private final RagRuntime runtime;
    private final int numCtx;
    private final RagControlRetriever retriever;
    private final RagControlReportStore reportStore;

    private ActiveRun active;

    public RagControlService(RagControlConfig config, ModelPort model, RagRuntime runtime,
                             int numCtx, RagControlRetriever retriever,
                             RagControlReportStore reportStore) {
        if (config == null) {
            throw new IllegalArgumentException("Конфигурация контрольного прогона обязательна");
        }
        if (model == null) {
            throw new IllegalArgumentException("Модель обязательна");
        }
        if (runtime == null) {
            throw new IllegalArgumentException("RAG runtime обязателен");
        }
        if (retriever == null) {
            throw new IllegalArgumentException("Контрольный поиск обязателен");
        }
        if (reportStore == null) {
            throw new IllegalArgumentException("Хранилище отчётов обязательно");
        }
        if (numCtx <= 0) {
            throw new IllegalArgumentException("numCtx должен быть положительным: " + numCtx);
        }
        this.config = config;
        this.model = model;
        this.runtime = runtime;
        this.numCtx = numCtx;
        this.retriever = retriever;
        this.reportStore = reportStore;
    }

    /**
     * Начинает прогон: проверяет готовность RAG, читает 10 вопросов и 5 ловушек,
     * создаёт runId.
     */
    public synchronized StartResponse start() {
        requireUsable();
        if (active != null) {
            throw new RagControlException("Прогон уже идёт: " + active.runId, true);
        }
        String problem = availabilityProblem();
        if (problem != null) {
            throw new RagControlException("Контрольный прогон недоступен: " + problem);
        }
        DocumentIndexStore store = runtime.indexStore();
        if (store == null) {
            throw new RagControlException("Файл индекса не найден: "
                    + runtime.config().indexDb());
        }
        RagControlQuestions loaded = new RagControlQuestionLoader(store,
                runtime.config().strategy()).load(Path.of(config.questionsPath()),
                Path.of(config.trapsPath()));

        ModelDescriptor descriptor = descriptor();
        String role = role(descriptor);
        ActiveRun run = new ActiveRun(UUID.randomUUID().toString(), role,
                provider(descriptor), modelId(descriptor),
                runtime.config().indexDb(), runtime.config().strategy(),
                numCtx, config.topK(), config.reducedTopK(), loaded.questions(),
                loaded.traps(), Instant.now());
        active = run;

        List<QuestionInfo> knowledge = new ArrayList<>(run.questions.size());
        for (RagControlQuestion question : run.questions) {
            knowledge.add(new QuestionInfo(question.id(), question.question(),
                    question.category()));
        }
        List<TrapInfo> traps = new ArrayList<>(run.traps.size());
        for (RagControlTrap trap : run.traps) {
            traps.add(new TrapInfo(trap.id(), trap.question()));
        }
        return new StartResponse(run.runId, run.role, run.provider, run.modelId,
                run.indexDb, run.strategy, run.contextLimit, run.topK, run.reducedTopK,
                List.copyOf(knowledge), List.copyOf(traps));
    }

    /**
     * Выполняет один запрос прогона.
     *
     * @param runId      id прогона
     * @param questionId id вопроса или ловушки
     * @param phase      {@code full}, {@code trap} или {@code reduced}
     * @return результат запроса
     */
    public synchronized RagControlResult ask(String runId, String questionId, String phase) {
        ActiveRun run = requireRun(runId);
        if (questionId == null || questionId.isBlank()) {
            throw new RagControlException("questionId обязателен");
        }
        String id = questionId.strip();
        String value = phase == null ? "" : phase.strip().toLowerCase(Locale.ROOT);
        RagControlRunner runner = runner();
        switch (value) {
            case "full" -> {
                RagControlQuestion question = question(run, id);
                if (run.full.containsKey(id)) {
                    throw new RagControlException("Вопрос уже выполнен: " + id, true);
                }
                RagControlResult result = call(() -> runner.run(question, "full"));
                run.full.put(id, result);
                return result;
            }
            case "reduced" -> {
                RagControlQuestion question = question(run, id);
                RagControlResult full = run.full.get(id);
                if (full == null) {
                    throw new RagControlException("Сначала нужен full-результат: " + id,
                            true);
                }
                if (!full.correct()) {
                    throw new RagControlException("Сокращённый режим только для верных "
                            + "full-вопросов: " + id, true);
                }
                if (run.reduced.containsKey(id)) {
                    throw new RagControlException("Сокращённый результат уже есть: " + id,
                            true);
                }
                RagControlResult result = call(() -> runner.run(question, "reduced"));
                run.reduced.put(id, result);
                return result;
            }
            case "trap" -> {
                RagControlTrap trap = trap(run, id);
                if (run.trapResults.containsKey(id)) {
                    throw new RagControlException("Ловушка уже выполнена: " + id, true);
                }
                RagControlResult result = call(() -> runner.runTrap(trap));
                run.trapResults.put(id, result);
                return result;
            }
            default -> throw new RagControlException(
                    "phase должен быть full, trap или reduced: " + phase);
        }
    }

    /**
     * Завершает прогон, проверяет полноту, собирает отчёт и очищает run.
     *
     * @param runId id прогона
     * @return путь отчёта и число запросов
     */
    public synchronized FinishResponse finish(String runId) {
        ActiveRun run = requireRun(runId);
        List<String> missing = new ArrayList<>();
        for (RagControlQuestion question : run.questions) {
            if (!run.full.containsKey(question.id())) {
                missing.add("full:" + question.id());
            }
        }
        for (RagControlTrap trap : run.traps) {
            if (!run.trapResults.containsKey(trap.id())) {
                missing.add("trap:" + trap.id());
            }
        }
        for (RagControlQuestion question : run.questions) {
            RagControlResult full = run.full.get(question.id());
            if (full != null && full.correct() && !run.reduced.containsKey(question.id())) {
                missing.add("reduced:" + question.id());
            }
        }
        if (!missing.isEmpty()) {
            throw new RagControlException("Не хватает запросов: "
                    + String.join(", ", missing), true);
        }

        List<RagControlResult> knowledge = new ArrayList<>(run.questions.size());
        for (RagControlQuestion question : run.questions) {
            knowledge.add(run.full.get(question.id()));
        }
        List<RagControlResult> traps = new ArrayList<>(run.traps.size());
        for (RagControlTrap trap : run.traps) {
            traps.add(run.trapResults.get(trap.id()));
        }
        List<RagControlResult> reduced = new ArrayList<>();
        for (RagControlQuestion question : run.questions) {
            RagControlResult result = run.reduced.get(question.id());
            if (result != null) {
                reduced.add(result);
            }
        }

        RagControlReport.ContextLoss loss = RagControlReport.contextLoss(knowledge,
                run.reduced);
        RagControlReport.Summary summary = RagControlReport.Summary.of(knowledge, traps,
                reduced, loss);
        String path = config.resultsPath(run.role);
        RagControlReport report = new RagControlReport(RagControlReport.VERSION, run.role,
                run.provider, run.modelId, run.indexDb, run.strategy, run.contextLimit,
                run.topK, run.reducedTopK, config.schemaVersion(),
                run.startedAt.toString(), Instant.now().toString(),
                List.copyOf(knowledge), List.copyOf(traps), loss, summary);
        reportStore.save(report, Path.of(path));
        active = null;

        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("knowledge", knowledge.size());
        counts.put("traps", traps.size());
        counts.put("reduced", reduced.size());
        return new FinishResponse(path, counts);
    }

    /** Статус контрольного контура; сетевых вызовов не делает. */
    public synchronized Status status() {
        ModelDescriptor descriptor = descriptor();
        String role = role(descriptor);
        boolean enabled = config.configured() && config.enabled();
        String reason = config.problem();
        if (reason == null && !config.enabled()) {
            reason = "Контрольный прогон выключен в config/day28/rag-control.json";
        }
        if (reason == null && runtime.service() == null) {
            reason = "RAG-поиск недоступен: " + runtime.config().disabledReason();
        }
        int structural = chunks("structural");
        int fixed = chunks("fixed");
        return new Status(enabled, reason, role, provider(descriptor), modelId(descriptor),
                runtime.config().indexDb(), runtime.config().strategy(), structural,
                fixed, numCtx, config.topK(), config.reducedTopK(), config.maxRetries(),
                config.questionsPath(), config.trapsPath(), config.resultsPath(role),
                active != null);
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

    /** Причина недоступности конфигурации/зависимостей без сети. */
    private void requireUsable() {
        if (!config.configured()) {
            throw new RagControlException(config.problem());
        }
        if (!config.enabled()) {
            throw new RagControlException("Контрольный прогон выключен");
        }
        if (!runtime.config().configured()) {
            throw new RagControlException(runtime.config().problem());
        }
        if (!runtime.config().usable()) {
            throw new RagControlException("RAG выключен: "
                    + runtime.config().disabledReason());
        }
        if (runtime.service() == null) {
            throw new RagControlException("RAG-поиск недоступен: "
                    + runtime.config().disabledReason());
        }
        if (runtime.indexStore() == null) {
            throw new RagControlException("Файл индекса не найден: "
                    + runtime.config().indexDb());
        }
    }

    private ActiveRun requireRun(String runId) {
        if (active == null) {
            throw new RagControlException("Активный прогон не найден", true);
        }
        if (runId == null || runId.isBlank() || !active.runId.equals(runId.strip())) {
            throw new RagControlException("Неизвестный runId: " + runId, true);
        }
        return active;
    }

    private static RagControlQuestion question(ActiveRun run, String id) {
        for (RagControlQuestion question : run.questions) {
            if (question.id().equals(id)) {
                return question;
            }
        }
        throw new RagControlException("Неизвестный questionId: " + id);
    }

    private static RagControlTrap trap(ActiveRun run, String id) {
        for (RagControlTrap trap : run.traps) {
            if (trap.id().equals(id)) {
                return trap;
            }
        }
        throw new RagControlException("Неизвестный questionId ловушки: " + id);
    }

    private RagControlRunner runner() {
        return new RagControlRunner(model, retriever, config,
                runtime.config().collection(), numCtx);
    }

    private int chunks(String strategy) {
        DocumentIndexStore store = runtime.indexStore();
        if (store == null) {
            return 0;
        }
        try {
            DocumentIndexStore.StrategyMeta meta = store.meta(strategy);
            if (meta != null) {
                return meta.chunks();
            }
            return store.hasStrategy(strategy) ? store.readChunks(strategy).size() : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private ModelDescriptor descriptor() {
        try {
            return model.descriptor();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String role(ModelDescriptor descriptor) {
        return descriptor != null && descriptor.mode() == Mode.API ? "cloud" : "local";
    }

    private static String provider(ModelDescriptor descriptor) {
        return descriptor == null || descriptor.provider() == null
                ? "" : descriptor.provider();
    }

    private static String modelId(ModelDescriptor descriptor) {
        if (descriptor == null) {
            return "";
        }
        if (descriptor.id() != null && !descriptor.id().isBlank()) {
            return descriptor.id();
        }
        return descriptor.label() == null ? "" : descriptor.label();
    }

    private RagControlResult call(java.util.function.Supplier<RagControlResult> action) {
        try {
            return action.get();
        } catch (RagControlException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new RagControlException("Контрольный запрос не выполнен: "
                    + message(e), e);
        }
    }

    private static String message(Throwable e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    /** Метаданные вопроса для UI. */
    public record QuestionInfo(String id, String question, String category) {
    }

    /** Метаданные ловушки для UI. */
    public record TrapInfo(String id, String question) {
    }

    /** Ответ start. */
    public record StartResponse(String runId, String role, String provider, String model,
                                String indexDb, String strategy, int contextLimit,
                                int topK, int reducedTopK,
                                List<QuestionInfo> knowledge, List<TrapInfo> traps) {
        public StartResponse {
            knowledge = knowledge == null ? List.of() : List.copyOf(knowledge);
            traps = traps == null ? List.of() : List.copyOf(traps);
        }
    }

    /** Ответ finish. */
    public record FinishResponse(String path, Map<String, Integer> counts) {
        public FinishResponse {
            counts = counts == null ? Map.of()
                    : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(counts));
        }
    }

    /** Статус контрольного контура. */
    public record Status(boolean enabled,
                         String reason,
                         String role,
                         String provider,
                         String model,
                         String indexDb,
                         String strategy,
                         int structuralChunks,
                         int fixedChunks,
                         int contextLimit,
                         int topK,
                         int reducedTopK,
                         int maxRetries,
                         String questionsPath,
                         String trapsPath,
                         String resultsPath,
                         boolean active) {
    }

    private static final class ActiveRun {
        private final String runId;
        private final String role;
        private final String provider;
        private final String modelId;
        private final String indexDb;
        private final String strategy;
        private final int contextLimit;
        private final int topK;
        private final int reducedTopK;
        private final List<RagControlQuestion> questions;
        private final List<RagControlTrap> traps;
        private final Map<String, RagControlResult> full = new LinkedHashMap<>();
        private final Map<String, RagControlResult> trapResults = new LinkedHashMap<>();
        private final Map<String, RagControlResult> reduced = new LinkedHashMap<>();
        private final Instant startedAt;

        private ActiveRun(String runId, String role, String provider, String modelId,
                          String indexDb, String strategy, int contextLimit, int topK,
                          int reducedTopK, List<RagControlQuestion> questions,
                          List<RagControlTrap> traps, Instant startedAt) {
            this.runId = runId;
            this.role = role;
            this.provider = provider;
            this.modelId = modelId;
            this.indexDb = indexDb;
            this.strategy = strategy;
            this.contextLimit = contextLimit;
            this.topK = topK;
            this.reducedTopK = reducedTopK;
            this.questions = List.copyOf(questions);
            this.traps = List.copyOf(traps);
            this.startedAt = startedAt;
        }
    }
}
