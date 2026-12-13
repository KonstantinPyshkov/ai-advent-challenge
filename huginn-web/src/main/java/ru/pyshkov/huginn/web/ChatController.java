package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.pyshkov.huginn.agent.AgentService;
import ru.pyshkov.huginn.agent.rag.DialogueQuestionRestorer;
import ru.pyshkov.huginn.agent.rag.RagPromptBuilder;
import ru.pyshkov.huginn.agent.rag.RagSearchPipeline;
import ru.pyshkov.huginn.agent.rag.RagTurnResult;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;
import ru.pyshkov.huginn.agent.rag.SearchMode;
import ru.pyshkov.huginn.agent.rag.TaskMemoryQuestion;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@RestController
@RequestMapping("/api")
public class ChatController {

    /**
     * Стратегия сессии режима диалога Дня 25: восстановление вопроса из
     * истории, поиск по полному вопросу и память задачи.
     */
    private static final String DIALOGUE_STRATEGY = "dialogue";
    /** Размер сверки: обе выдачи сравниваются по top-5. */
    private static final int COMPARISON_TOP = 5;

    private final AgentService service;
    private final RagRuntime rag;
    private final ConversationStore conversations;
    private final MemoryService memory;
    private final DialogueQuestionRestorer restorer;
    private final ModelPort model;
    private final GenerationTracker generations;
    private final ExecutorService executor;
    private final ObjectMapper json;

    public ChatController(AgentService service, RagRuntime rag, ConversationStore conversations,
                          MemoryService memory, DialogueQuestionRestorer restorer,
                          ModelPort model, GenerationTracker generations,
                          ExecutorService executor, ObjectMapper json) {
        this.service = service;
        this.rag = rag;
        this.conversations = conversations;
        this.memory = memory;
        this.restorer = restorer;
        this.model = model;
        this.generations = generations;
        this.executor = executor;
        this.json = json;
    }

    @PostMapping(value = "/sessions/{id}/messages",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter send(@PathVariable("id") String id, @RequestBody MessageRequest request) {
        SseEmitter emitter = new SseEmitter(300_000L);
        AtomicBoolean errorSent = new AtomicBoolean(false);
        String content = request == null ? null : request.content();
        String ragMode = request == null ? null : request.ragMode();
        String ragStrategy = request == null ? null : request.ragStrategy();
        boolean ragRequested = request != null && Boolean.TRUE.equals(request.rag());
        generations.begin();
        try {
            executor.submit(() -> {
                try {
                    AgentSession session = conversations.find(id).orElse(null);
                    boolean dialogue = session != null
                            && DIALOGUE_STRATEGY.equals(session.strategy());
                    if (ragRequested || dialogue) {
                        RagRun run = dialogue
                                ? dialogueBlock(emitter, session, content, ragMode, ragStrategy)
                                : ragBlock(emitter, content, ragMode, ragStrategy);
                        if (run == null) {
                            // rag_error уже отправлен: без RAG не отвечаем.
                            return;
                        }
                        if (run.context().isEmpty() && !run.memoryAnswerRequired()) {
                            // Поиск не нашёл релевантных фрагментов: детерминированный
                            // отказ без вызова модели. В режиме диалога наблюдение
                            // сохраняет извлечённые факты и память до отказа.
                            if (dialogue) {
                                service.observe(id, content);
                            }
                            RagTurnResult fixed = service.sendFixed(id, content,
                                    RagPromptBuilder.THRESHOLD_REFUSAL, "threshold", event -> {
                                    });
                            emit(emitter, "turn_started", Map.of("sessionId", id));
                            emit(emitter, "rag_evidence", fixed.answer());
                            emitFinal(emitter, fixed.turn().content());
                        } else {
                            // Сырой TurnFinished не должен уйти в SSE: в history и в
                            // final попадает только очищенный ответ после разбора.
                            Consumer<AgentEvent> wrapped = event -> {
                                if (event instanceof AgentEvent.AgentError) {
                                    errorSent.set(true);
                                }
                                if (event instanceof AgentEvent.TurnFinished) {
                                    return;
                                }
                                send(emitter, event);
                            };
                            RagTurnResult result = dialogue
                                    ? service.sendRag(id, content, run.restoredQuestion(),
                                            run.prompt(), run.context(),
                                            run.memoryAnswerRequired(), wrapped)
                                    : service.sendRag(id, content, run.prompt(), run.context(),
                                            wrapped);
                            emit(emitter, "rag_evidence", result.answer());
                            emitFinal(emitter, result.turn().content());
                        }
                    } else {
                        service.send(id, content, event -> {
                            if (event instanceof AgentEvent.AgentError) {
                                errorSent.set(true);
                            }
                            send(emitter, event);
                        });
                    }
                } catch (RuntimeException e) {
                    if (!errorSent.get()) {
                        send(emitter, new AgentEvent.AgentError(e.getMessage()));
                    }
                } finally {
                    generations.end();
                    emitter.complete();
                }
            });
        } catch (RuntimeException e) {
            // Задача не принята исполнителем: счётчик не должен «залипнуть».
            generations.end();
            throw e;
        }
        return emitter;
    }

    /** Стратегия структурной нарезки. */
    private static final String STRATEGY_STRUCTURAL = "structural";
    /** Стратегия фиксированной нарезки. */
    private static final String STRATEGY_FIXED = "fixed";

    /** Разобранные параметры поиска: режим, нарезка и коллекция. */
    private record SearchSetup(SearchMode mode, String strategy, String collection) {
    }

    /**
     * Проверяет режим и нарезку RAG-запроса.
     *
     * @return параметры поиска или {@code null}, если отправлен {@code rag_error}
     */
    private SearchSetup searchSetup(SseEmitter emitter, String ragMode, String ragStrategy,
                                    RagConfig config) {
        SearchMode mode;
        try {
            mode = ragMode == null ? SearchMode.FULL : SearchMode.fromId(ragMode);
        } catch (IllegalArgumentException e) {
            emit(emitter, "rag_error", Map.of("message", message(e)));
            return null;
        }
        String rawStrategy = ragStrategy == null ? config.strategy() : ragStrategy;
        String strategy = rawStrategy == null ? "" : rawStrategy.strip();
        if (!STRATEGY_STRUCTURAL.equals(strategy) && !STRATEGY_FIXED.equals(strategy)) {
            emit(emitter, "rag_error", Map.of("message", "Неизвестная нарезка RAG: "
                    + (strategy.isBlank() ? "пусто" : strategy)
                    + ". Допустимые: structural, fixed"));
            return null;
        }
        String collection = STRATEGY_FIXED.equals(strategy)
                ? config.fixedCollection() : config.collection();
        return new SearchSetup(mode, strategy, collection);
    }

    /**
     * Выполняет двухэтапный поиск, отправляет {@code rag_context} и строит
     * промпт с обязательными источниками и цитатами. Это прежний путь без
     * режима диалога: переформулировка Дня 23 и отказ по порогу не меняются.
     *
     * @return промпт, полные найденные чанки и payload трассы или {@code null},
     *         если отправлен {@code rag_error} и отвечать без RAG нельзя
     */
    private RagRun ragBlock(SseEmitter emitter, String content, String ragMode,
                            String ragStrategy) {
        RagConfig config = rag.config();
        RagSearchPipeline pipeline = rag.pipeline();
        if (pipeline == null) {
            String reason = config == null ? null : config.disabledReason();
            emit(emitter, "rag_error", Map.of("message", "RAG-поиск недоступен"
                    + (reason == null || reason.isBlank() ? "" : ": " + reason)));
            return null;
        }
        SearchSetup setup = searchSetup(emitter, ragMode, ragStrategy, config);
        if (setup == null) {
            return null;
        }

        RagSearchPipeline.PreparedQuery prepared;
        RagSearchPipeline.SearchResult result;
        try {
            prepared = pipeline.prepare(content, setup.mode().rewrite());
            result = pipeline.search(prepared, setup.mode(), setup.strategy(),
                    setup.collection());
        } catch (RuntimeException e) {
            emit(emitter, "rag_error", Map.of("message",
                    "RAG-поиск не удался: " + message(e)));
            return null;
        }

        Map<String, Object> ragPayload = payload(prepared, result, setup.mode(),
                setup.strategy(), setup.collection(), false);
        emit(emitter, "rag_context", ragPayload);
        String prompt = new RagPromptBuilder().withCitations(result.context());
        return new RagRun(prompt, result.context(), ragPayload, false, null);
    }

    /**
     * RAG-ход режима диалога: восстановление вопроса из истории, основной
     * поиск по восстановленному вопросу и сверка с исходной фразой.
     *
     * <p>Сначала отправляется {@code rag_context} (с флагом {@code memoryOnly}),
     * затем {@code rag_restore}. Второй поиск выполняется только когда вопрос
     * изменился; при полном вопросе сверки нет. Промпт отвечает по
     * восстановленному вопросу; для явного вопроса о памяти берётся вариант с
     * блоком «Память задачи».</p>
     *
     * @return промпт, найденные чанки, payload и требование ответа из памяти
     *         или {@code null}, если отправлен {@code rag_error}
     */
    private RagRun dialogueBlock(SseEmitter emitter, AgentSession session, String content,
                                 String ragMode, String ragStrategy) {
        RagConfig config = rag.config();
        RagSearchPipeline pipeline = rag.pipeline();
        if (pipeline == null) {
            String reason = config == null ? null : config.disabledReason();
            emit(emitter, "rag_error", Map.of("message", "RAG-поиск недоступен"
                    + (reason == null || reason.isBlank() ? "" : ": " + reason)));
            return null;
        }
        SearchSetup setup = searchSetup(emitter, ragMode, ragStrategy, config);
        if (setup == null) {
            return null;
        }
        String memoryBlock = memory.block(session.id());
        boolean memoryPresent = memoryBlock != null && !memoryBlock.isBlank();

        DialogueQuestionRestorer.Restored restored;
        RagSearchPipeline.PreparedQuery prepared;
        RagSearchPipeline.SearchResult result;
        RagSearchPipeline.SearchResult rawResult = null;
        try {
            // На первом сообщении истории нет: restorer сам не вызывает модель.
            restored = restorer.restore(session.messages(), memoryBlock, content);
            prepared = pipeline.prepareExact(restored.question());
            result = pipeline.search(prepared, setup.mode(), setup.strategy(),
                    setup.collection());
            if (restored.changed()) {
                rawResult = pipeline.search(pipeline.prepareExact(content), setup.mode(),
                        setup.strategy(), setup.collection());
            }
        } catch (RuntimeException e) {
            emit(emitter, "rag_error", Map.of("message",
                    "RAG-поиск не удался: " + message(e)));
            return null;
        }

        boolean memoryQuestion = TaskMemoryQuestion.triggersAnswer(content);
        boolean memoryOnly = result.context().isEmpty() && memoryQuestion && memoryPresent;
        Map<String, Object> ragPayload = payload(prepared, result, setup.mode(),
                setup.strategy(), setup.collection(), memoryOnly);
        emit(emitter, "rag_context", ragPayload);
        emit(emitter, "rag_restore", restorePayload(content, restored, rawResult, result));

        boolean memoryAnswerRequired = memoryQuestion && memoryPresent;
        RagPromptBuilder prompts = new RagPromptBuilder();
        String prompt = memoryQuestion
                ? prompts.withCitationsAndTaskMemory(result.context(), restored.question(),
                        memoryPresent)
                : prompts.withCitations(result.context(), restored.question());
        return new RagRun(prompt, result.context(), ragPayload, memoryAnswerRequired,
                restored.question());
    }

    /**
     * Промпт RAG-хода, полные чанки для сверки цитат и payload трассы.
     *
     * @param prompt               системный промпт с фрагментами
     * @param context              найденные чанки; пустой список — отказ по порогу
     *                             или ответ из памяти задачи
     * @param payload              данные уже отправленного {@code rag_context}
     * @param memoryAnswerRequired требуется ли ответ из памяти задачи
     * @param restoredQuestion     восстановленный вопрос для ответа модели;
     *                             {@code null} в обычном RAG-режиме
     */
    private record RagRun(String prompt, List<ScoredChunk> context,
                          Map<String, Object> payload, boolean memoryAnswerRequired,
                          String restoredQuestion) {
    }

    /** Отправляет очищенный ответ как {@code final}. */
    private void emitFinal(SseEmitter emitter, String content) {
        send(emitter, new AgentEvent.TurnFinished(content == null ? "" : content));
    }

    /**
     * Payload {@code rag_context}: трассировка, источники и кандидаты без текстов.
     *
     * @param memoryOnly контекст пуст и ответ идёт из памяти задачи
     */
    private static Map<String, Object> payload(RagSearchPipeline.PreparedQuery prepared,
                                               RagSearchPipeline.SearchResult result,
                                               SearchMode mode, String strategy,
                                               String collection, boolean memoryOnly) {
        RagSearchPipeline.SearchStats stats = result.stats();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mode", mode.id());
        payload.put("strategy", strategy);
        payload.put("collection", collection);
        payload.put("threshold", stats.threshold());
        payload.put("retrieveTopK", stats.retrieveTopK());
        payload.put("topK", stats.topK());
        payload.put("query", prepared.query());
        payload.put("original", prepared.original());
        payload.put("rewriteChanged", stats.rewriteChanged());
        payload.put("rewriteError", stats.rewriteError());

        Map<String, Object> counters = new LinkedHashMap<>();
        counters.put("vectorFound", stats.vectorFound());
        counters.put("vectorPassed", stats.vectorPassed());
        counters.put("vectorDropped", stats.vectorDropped());
        counters.put("lexicalFound", stats.lexicalFound());
        counters.put("fused", stats.fused());
        counters.put("context", stats.context());
        payload.put("stats", counters);

        Map<String, String> originById = new HashMap<>();
        for (RagSearchPipeline.SearchCandidate candidate : result.candidates()) {
            originById.put(candidate.chunkId(), candidate.origin());
        }
        List<Map<String, Object>> chunks = new ArrayList<>(result.context().size());
        for (ScoredChunk chunk : result.context()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("chunkId", chunk.chunkId());
            item.put("title", chunk.title());
            item.put("section", chunk.section());
            item.put("source", chunk.source());
            item.put("score", chunk.score());
            item.put("origin", originById.getOrDefault(chunk.chunkId(), "vector"));
            chunks.add(item);
        }
        payload.put("chunks", chunks);

        List<Map<String, Object>> candidates = new ArrayList<>(result.candidates().size());
        for (RagSearchPipeline.SearchCandidate candidate : result.candidates()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("chunkId", candidate.chunkId());
            item.put("title", candidate.title());
            item.put("section", candidate.section());
            item.put("source", candidate.source());
            item.put("vectorScore", candidate.vectorScore());
            item.put("lexicalScore", candidate.lexicalScore());
            item.put("origin", candidate.origin());
            item.put("status", candidate.status());
            item.put("rank", candidate.rank());
            candidates.add(item);
        }
        payload.put("candidates", candidates);
        payload.put("memoryOnly", memoryOnly);
        return payload;
    }

    /**
     * Payload {@code rag_restore}: исходная и восстановленная фразы, признак
     * изменения и сравнительные top-5 выдач.
     *
     * <p>Второй поиск выполняется только при {@code changed}, поэтому без
     * изменения вопроса {@code rawTop} пуст; {@code restoredTop} — top-5
     * основного поиска, он есть всегда.</p>
     */
    private static Map<String, Object> restorePayload(
            String original, DialogueQuestionRestorer.Restored restored,
            RagSearchPipeline.SearchResult rawResult,
            RagSearchPipeline.SearchResult restoredResult) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("original", original);
        payload.put("restored", restored.question());
        payload.put("changed", restored.changed());
        payload.put("error", restored.error());
        payload.put("rawTop", comparisonTop(rawResult));
        payload.put("restoredTop", comparisonTop(restoredResult));
        return payload;
    }

    /** Top-5 выдачи для сверки: чанк, документ, раздел и позиция. */
    private static List<Map<String, Object>> comparisonTop(
            RagSearchPipeline.SearchResult result) {
        if (result == null) {
            return List.of();
        }
        List<Map<String, Object>> top = new ArrayList<>(COMPARISON_TOP);
        for (RagSearchPipeline.SearchCandidate candidate : result.candidates()) {
            if (top.size() >= COMPARISON_TOP) {
                break;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("chunkId", candidate.chunkId());
            item.put("source", candidate.source());
            item.put("section", candidate.section());
            item.put("rank", candidate.rank());
            top.add(item);
        }
        return top;
    }

    private void emit(SseEmitter emitter, String name, Object payload) {
        try {
            emitter.send(SseEmitter.event().name(name).data(json.writeValueAsString(payload)));
        } catch (IOException e) {
            throw new RuntimeException("SSE client disconnected", e);
        }
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    private void send(SseEmitter emitter, AgentEvent event) {
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            String name;
            switch (event) {
                case AgentEvent.TurnStarted started -> {
                    name = "turn_started";
                    data.put("sessionId", started.sessionId());
                }
                case AgentEvent.ReasoningDelta delta -> {
                    name = "reasoning";
                    data.put("text", delta.text());
                }
                case AgentEvent.ModelDelta delta -> {
                    name = "model_delta";
                    data.put("text", delta.text());
                }
                case AgentEvent.ToolCallRequested call -> {
                    name = "tool_call";
                    data.put("id", call.call().id());
                    data.put("name", call.call().name());
                    data.put("arguments", call.call().arguments());
                }
                case AgentEvent.ToolResultReady result -> {
                    name = "tool_result";
                    data.put("id", result.result().toolCallId());
                    data.put("name", result.result().toolName());
                    data.put("content", result.result().content());
                    data.put("error", result.result().error());
                }
                case AgentEvent.ContextWarning warning -> {
                    name = "context_warning";
                    data.put("estimatedTokens", warning.estimatedTokens());
                    data.put("limit", warning.limit());
                }
                case AgentEvent.SummaryUpdated summary -> {
                    name = "summary_updated";
                    data.put("from", summary.from());
                    data.put("through", summary.through());
                    data.put("summaryTokens", summary.summaryTokens());
                    data.put("summary", summary.summary());
                }
                case AgentEvent.SummaryWarning warning -> {
                    name = "summary_warning";
                    data.put("message", warning.message());
                }
                case AgentEvent.FactsUpdated facts -> {
                    name = "facts_updated";
                    data.put("count", facts.count());
                    data.put("facts", facts.facts());
                }
                case AgentEvent.FactsWarning warning -> {
                    name = "facts_warning";
                    data.put("message", warning.message());
                }
                case AgentEvent.AuxiliaryUsage aux -> {
                    name = "aux_usage";
                    data.put("purpose", aux.purpose());
                    data.put("promptTokens", aux.usage().promptTokens());
                    data.put("completionTokens", aux.usage().completionTokens());
                    data.put("totalTokens", aux.usage().totalTokens());
                }
                case AgentEvent.UsageUpdated usage -> {
                    name = "usage";
                    data.put("promptTokens", usage.usage().promptTokens());
                    data.put("completionTokens", usage.usage().completionTokens());
                    data.put("totalTokens", usage.usage().totalTokens());
                    data.put("durationMs", usage.usage().durationMs());
                    data.put("tokensPerSecond", usage.usage().tokensPerSecond());
                    data.put("cachedTokens", usage.usage().cachedTokens());
                    Integer prompt = usage.usage().promptTokens();
                    Integer cached = usage.usage().cachedTokens();
                    data.put("cacheHitPercent", prompt == null || prompt == 0 || cached == null
                            ? null : Math.round(1000.0 * cached / prompt) / 10.0);
                    // Метрики генерации: только когда провайдер их сообщил.
                    ModelMetrics metrics = usage.usage().metrics();
                    if (metrics != null) {
                        data.put("model", metrics.model());
                        data.put("loadMs", metrics.loadMs());
                        data.put("firstTokenMs", metrics.firstTokenMs());
                        data.put("promptEvalMs", metrics.promptEvalMs());
                        data.put("evalMs", metrics.evalMs());
                        data.put("numCtx", metrics.numCtx());
                        data.put("keepAlive", metrics.keepAlive());
                    }
                }
                case AgentEvent.PipelineUpdated updated -> {
                    name = "pipeline";
                    var state = updated.state();
                    data.put("processId", state.processId());
                    data.put("title", state.title());
                    data.put("state", state.state());
                    data.put("line", state.line());
                    List<Map<String, Object>> steps = new ArrayList<>();
                    for (var step : state.steps()) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("index", step.index());
                        item.put("tool", step.tool());
                        item.put("status", step.status());
                        item.put("canProceed", step.canProceed());
                        item.put("comment", step.comment());
                        item.put("durationMs", step.durationMs());
                        steps.add(item);
                    }
                    data.put("steps", steps);
                }
                case AgentEvent.InvariantBlocked blocked -> {
                    name = "invariant_blocked";
                    data.put("titles", blocked.titles());
                    data.put("count", blocked.count());
                }
                case AgentEvent.MemoryChanged changed -> {
                    name = "memory_changed";
                    data.put("key", changed.key());
                    data.put("action", changed.action());
                    data.put("oldValue", changed.oldValue());
                    data.put("newValue", changed.newValue());
                }
                case AgentEvent.TurnFinished finished -> {
                    name = "final";
                    data.put("content", finished.content());
                    data.put("model", model.descriptor().id());
                }
                case AgentEvent.AgentError error -> {
                    name = "agent_error";
                    data.put("message", error.message());
                }
            }
            emitter.send(SseEmitter.event().name(name).data(json.writeValueAsString(data)));
        } catch (IOException e) {
            throw new RuntimeException("SSE client disconnected", e);
        }
    }

    /**
     * Запрос сообщения.
     *
     * @param content     текст сообщения
     * @param rag         использовать ли RAG; {@code null} и {@code false} — без RAG
     * @param ragMode     режим поиска {@code vector}, {@code vector-threshold},
     *                    {@code vector-lexical} или {@code full};
     *                    {@code null} — {@code full}
     * @param ragStrategy нарезка {@code structural} или {@code fixed};
     *                    {@code null} — стратегия из конфига
     */
    public record MessageRequest(String content, Boolean rag, String ragMode,
                                 String ragStrategy) {
    }
}
