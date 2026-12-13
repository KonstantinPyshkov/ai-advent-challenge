package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.GenerationCancelledException;
import ru.pyshkov.huginn.core.MessageStatus;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@RestController
@RequestMapping("/api")
public class ChatController {

    /** Отказ второго запроса на время генерации. */
    public static final String BUSY_MESSAGE =
            "Модель занята: идёт генерация. Дождитесь ответа или нажмите «Стоп».";

    /** Причина отмены: пользователь нажал «Стоп». */
    public static final String REASON_USER = "user";
    /** Причина отмены: вкладка закрыта или поток событий оборвался. */
    public static final String REASON_CLIENT = "client";

    private static final long SSE_TIMEOUT_MS = 300_000L;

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
    private final GenerationRegistry slots;
    private final ModelPhaseProbe phaseProbe;
    private final ExecutorService executor;
    private final ScheduledExecutorService sseScheduler;
    private final ObjectMapper json;
    private final Day29Service day29;
    private final HybridService hybrid;
    private long phaseTickMs = PhaseTicker.TICK_MS;

    /** Прежняя сигнатура без гибридного режима: для старых самотестов. */
    public ChatController(AgentService service, RagRuntime rag, ConversationStore conversations,
                          MemoryService memory, DialogueQuestionRestorer restorer,
                          ModelPort model, GenerationTracker generations,
                          GenerationRegistry slots, ModelPhaseProbe phaseProbe,
                          ExecutorService executor, ScheduledExecutorService sseScheduler,
                          ObjectMapper json, Day29Service day29) {
        this(service, rag, conversations, memory, restorer, model, generations, slots,
                phaseProbe, executor, sseScheduler, json, day29, null);
    }

    @Autowired
    public ChatController(AgentService service, RagRuntime rag, ConversationStore conversations,
                          MemoryService memory, DialogueQuestionRestorer restorer,
                          ModelPort model, GenerationTracker generations,
                          GenerationRegistry slots, ModelPhaseProbe phaseProbe,
                          ExecutorService executor, ScheduledExecutorService sseScheduler,
                          ObjectMapper json, Day29Service day29, HybridService hybrid) {
        this.service = service;
        this.rag = rag;
        this.conversations = conversations;
        this.memory = memory;
        this.restorer = restorer;
        this.model = model;
        this.generations = generations;
        this.slots = slots;
        this.phaseProbe = phaseProbe;
        this.executor = executor;
        this.sseScheduler = sseScheduler;
        this.json = json;
        this.day29 = day29;
        this.hybrid = hybrid;
    }

    /**
     * Запускает ход и отдаёт его события потоком.
     *
     * <p>Слот занят? Тогда в поток уходит одно событие {@code agent_error} с
     * кодом {@code BUSY}: единый тип возврата и одинаковое поведение в
     * браузере, а модель для второго запроса не вызывается.</p>
     *
     * @return поток SSE-событий; при занятом слоте — уже завершённый поток с
     *         {@code agent_error}
     */
    @PostMapping("/sessions/{id}/messages")
    public SseEmitter send(@PathVariable("id") String id,
                           @RequestBody(required = false) MessageRequest request) {
        String requestId = request == null || request.requestId() == null
                || request.requestId().isBlank()
                ? UUID.randomUUID().toString()
                : request.requestId().strip();
        GenerationRegistry.Generation generation = slots.begin(requestId, id, modelId());
        if (generation == null) {
            return busyEmitter();
        }
        SseEmitter emitter = newEmitter();
        AtomicBoolean finished = new AtomicBoolean(false);
        EventSink raw = (name, payload) -> emitter.send(
                SseEmitter.event().name(name).data(json.writeValueAsString(payload)));
        emitter.onCompletion(() -> clientGone(generation, finished));
        emitter.onError(error -> clientGone(generation, finished));
        emitter.onTimeout(() -> clientGone(generation, finished));
        startTurn(id, request, generation, raw, finished, emitter::complete);
        return emitter;
    }

    /** Эмиттер хода. Самотесты подменяют его записывающей заглушкой. */
    SseEmitter newEmitter() {
        return new SseEmitter(SSE_TIMEOUT_MS);
    }

    /**
     * Ответ на второй запрос во время генерации: одно {@code agent_error} с
     * кодом {@code BUSY} и сразу завершение потока.
     */
    private SseEmitter busyEmitter() {
        SseEmitter emitter = newEmitter();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("message", BUSY_MESSAGE);
        payload.put("code", "BUSY");
        payload.put("retryable", true);
        try {
            emitter.send(SseEmitter.event().name("agent_error")
                    .data(json.writeValueAsString(payload)));
        } catch (IOException | RuntimeException e) {
            // Клиент уже отключён: запись в эмиттер игнорируется.
        }
        emitter.complete();
        return emitter;
    }

    /**
     * Отмена активного хода. Отмена кооперативная: флаг увидит потребитель
     * событий и закроет поток к модели.
     *
     * @return {@code 200 {"cancelled":true,"reason":...}} или
     *         {@code 404 {"cancelled":false}}, если такого хода нет
     */
    @PostMapping("/sessions/{id}/messages/{requestId}/cancel")
    public ResponseEntity<Map<String, Object>> cancel(
            @PathVariable("id") String id,
            @PathVariable("requestId") String requestId,
            @RequestBody(required = false) CancelRequest request) {
        String requested = request == null ? null : request.reason();
        String reason = requested == null ? "" : requested.strip().toLowerCase(Locale.ROOT);
        if (!REASON_CLIENT.equals(reason)) {
            reason = REASON_USER;
        }
        if (!slots.cancel(id, requestId, reason)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("cancelled", false));
        }
        return ResponseEntity.ok(Map.of("cancelled", true, "reason", reason));
    }

    /** Период такта фаз; самотесты уменьшают его, чтобы не ждать 700 мс. */
    void phaseTickMs(long value) {
        this.phaseTickMs = value <= 0 ? PhaseTicker.TICK_MS : value;
    }

    /** Выполняет ход в фоновом потоке и всегда освобождает слот. */
    void startTurn(String sessionId, MessageRequest request,
                   GenerationRegistry.Generation generation, EventSink raw,
                   AtomicBoolean finished, Runnable onComplete) {
        TurnState state = new TurnState();
        generations.begin();
        try {
            executor.submit(() -> {
                PhaseTicker ticker = new PhaseTicker(raw, generation, phaseProbe,
                        sseScheduler, provider(), phaseTickMs);
                EventSink sink = guardedSink(generation, raw);
                try {
                    runTurn(sessionId, request, generation, sink, ticker, state);
                } catch (GenerationCancelledException e) {
                    ticker.close();
                    emitCancelled(raw, generation, e.reason());
                    savePartial(sessionId, contentOf(request), generation, state,
                            cancelledStatus(e.reason()));
                } catch (RuntimeException e) {
                    ticker.close();
                    if (generation.cancelled()) {
                        emitCancelled(raw, generation, generation.cancelReason());
                        savePartial(sessionId, contentOf(request), generation, state,
                                cancelledStatus(generation.cancelReason()));
                    } else {
                        if (!state.errorSent.get()) {
                            try {
                                emit(raw, "agent_error", errorPayload(e));
                            } catch (RuntimeException writeFailure) {
                                // Эмиттер уже закрыт: ошибку не показать, а
                                // сохранение частичного ответа прерывать нельзя.
                                generation.cancel(REASON_CLIENT);
                            }
                        }
                        if (generation.cancelled()) {
                            savePartial(sessionId, contentOf(request), generation, state,
                                    cancelledStatus(generation.cancelReason()));
                        } else {
                            savePartial(sessionId, contentOf(request), generation, state,
                                    MessageStatus.INTERRUPTED);
                        }
                    }
                } finally {
                    finished.set(true);
                    ticker.close();
                    generations.end();
                    slots.end(generation);
                    onComplete.run();
                }
            });
        } catch (RuntimeException e) {
            // Задача не принята исполнителем: слот не должен «залипнуть».
            generations.end();
            slots.end(generation);
            throw e;
        }
    }

    /** Потребитель проверяет флаг отмены перед каждой записью в поток. */
    private static EventSink guardedSink(GenerationRegistry.Generation generation,
                                         EventSink raw) {
        return (name, payload) -> {
            if (generation.cancelled()) {
                throw new GenerationCancelledException(generation.cancelReason());
            }
            try {
                raw.send(name, payload);
            } catch (IOException e) {
                generation.cancel(REASON_CLIENT);
                throw e;
            } catch (RuntimeException e) {
                // Закрытый эмиттер может бросить и unchecked-исключение.
                generation.cancel(REASON_CLIENT);
                throw new GenerationCancelledException(REASON_CLIENT, e);
            }
        };
    }

    /** Выполняет сам ход; {@code true}, если финальный ответ уже отправлен. */
    private boolean runTurn(String id, MessageRequest request,
                            GenerationRegistry.Generation generation, EventSink sink,
                            PhaseTicker ticker, TurnState state) {
        String content = contentOf(request);
        if (hybrid != null && hybrid.active()) {
            return runHybridTurn(id, content, generation, sink, ticker, state);
        }
        if (day29 != null && day29.active()) {
            return runDay29Turn(id, content, generation, sink, ticker, state);
        }
        String ragMode = request == null ? null : request.ragMode();
        String ragStrategy = request == null ? null : request.ragStrategy();
        boolean ragRequested = request != null && Boolean.TRUE.equals(request.rag());

        Consumer<AgentEvent> plain = event -> {
            checkCancelled(generation);
            boolean firstToken = isFirstToken(event, generation);
            observeEvent(event, generation, state);
            if (firstToken) {
                ticker.tokenSeen();
            }
            if (event instanceof AgentEvent.TurnFinished) {
                // Последний такт фаз не должен опережать финальный ответ.
                ticker.close();
            }
            sendEvent(sink, event);
            if (event instanceof AgentEvent.TurnStarted) {
                ticker.start();
            }
        };
        // В RAG-пути сырой TurnFinished не уходит в SSE: финальный очищенный
        // ответ отправляет контроллер после разбора.
        Consumer<AgentEvent> wrapped = event -> {
            checkCancelled(generation);
            boolean firstToken = isFirstToken(event, generation);
            observeEvent(event, generation, state);
            if (firstToken) {
                ticker.tokenSeen();
            }
            if (event instanceof AgentEvent.TurnFinished) {
                return;
            }
            sendEvent(sink, event);
            if (event instanceof AgentEvent.TurnStarted) {
                ticker.start();
            }
        };

        AgentSession session = conversations.find(id).orElse(null);
        state.baseMessages = session == null ? -1 : session.messages().size();
        boolean dialogue = session != null
                && DIALOGUE_STRATEGY.equals(session.strategy());
        if (ragRequested || dialogue) {
            RagRun run = dialogue
                    ? dialogueBlock(sink, session, content, ragMode, ragStrategy)
                    : ragBlock(sink, content, ragMode, ragStrategy);
            if (run == null) {
                // rag_error уже отправлен: без RAG не отвечаем.
                return false;
            }
            if (run.context().isEmpty() && !run.memoryAnswerRequired()) {
                // Поиск не нашёл релевантных фрагментов: детерминированный
                // отказ без вызова модели.
                if (dialogue) {
                    service.observe(id, content);
                }
                RagTurnResult fixed = service.sendFixed(id, content,
                        RagPromptBuilder.THRESHOLD_REFUSAL, "threshold", event -> {
                        });
                emit(sink, "turn_started", Map.of("sessionId", id));
                ticker.start();
                emit(sink, "rag_evidence", fixed.answer());
                ticker.close();
                emitFinal(sink, fixed.turn().content());
                state.finalSent.set(true);
            } else {
                RagTurnResult result = dialogue
                        ? service.sendRag(id, content, run.restoredQuestion(),
                                run.prompt(), run.context(),
                                run.memoryAnswerRequired(), wrapped)
                        : service.sendRag(id, content, run.prompt(), run.context(),
                                wrapped);
                emit(sink, "rag_evidence", result.answer());
                ticker.close();
                emitFinal(sink, result.turn().content());
                state.finalSent.set(true);
            }
        } else {
            service.send(id, content, plain);
        }
        return state.finalSent.get();
    }

    /**
     * Ход режима «Оптимизация локальной LLM» (День 29): вопросы идут строго по
     * плану прогона, ответ и события формирует {@link Day29Service}.
     */
    private boolean runDay29Turn(String id, String content,
                                 GenerationRegistry.Generation generation,
                                 EventSink sink, PhaseTicker ticker, TurnState state) {
        AgentSession session = conversations.find(id).orElse(null);
        state.baseMessages = session == null ? -1 : session.messages().size();
        try {
            emit(sink, "turn_started", Map.of("sessionId", id));
            ticker.start();
            day29.answerTurn(id, content, sink, event -> {
                checkCancelled(generation);
                if (event instanceof AgentEvent.ModelDelta
                        || event instanceof AgentEvent.ReasoningDelta) {
                    generation.markGenerating();
                    ticker.tokenSeen();
                }
            });
        } catch (GenerationCancelledException e) {
            day29.abort(e.reason());
            throw e;
        }
        ticker.close();
        state.finalSent.set(true);
        return true;
    }

    /**
     * Ход гибридного режима (День 30): маршрут, локальный первый ход, проверка
     * и, при провале, облако. События формирует {@link HybridService}.
     */
    private boolean runHybridTurn(String id, String content,
                                  GenerationRegistry.Generation generation,
                                  EventSink sink, PhaseTicker ticker, TurnState state) {
        AgentSession session = conversations.find(id).orElse(null);
        state.baseMessages = session == null ? -1 : session.messages().size();
        try {
            emit(sink, "turn_started", Map.of("sessionId", id));
            ticker.start();
            hybrid.answerTurn(id, content, sink);
        } catch (GenerationCancelledException e) {
            hybrid.abort(e.reason());
            throw e;
        }
        ticker.close();
        state.finalSent.set(true);
        return true;
    }

    /** Потребитель событий: флаг отмены проверяется до любой обработки. */
    private static void checkCancelled(GenerationRegistry.Generation generation) {
        if (generation.cancelled()) {
            throw new GenerationCancelledException(generation.cancelReason());
        }
    }

    /** Первый токен ответа или рассуждения: фаза GENERATING нужна сразу. */
    private static boolean isFirstToken(AgentEvent event,
                                        GenerationRegistry.Generation generation) {
        return (event instanceof AgentEvent.ModelDelta
                || event instanceof AgentEvent.ReasoningDelta)
                && !generation.generating();
    }

    /** Копит текст ответа и отмечает служебные события хода. */
    private static void observeEvent(AgentEvent event,
                                     GenerationRegistry.Generation generation,
                                     TurnState state) {
        if (event instanceof AgentEvent.ModelDelta delta) {
            generation.append(delta.text());
        } else if (event instanceof AgentEvent.ReasoningDelta) {
            generation.markGenerating();
        } else if (event instanceof AgentEvent.TurnFinished) {
            state.finalSent.set(true);
        } else if (event instanceof AgentEvent.AgentError) {
            state.errorSent.set(true);
        }
    }

    /** Отправляет событие отмены и больше ничего не пишет в эмиттер. */
    private void emitCancelled(EventSink raw, GenerationRegistry.Generation generation,
                               String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reason", reason == null ? REASON_CLIENT : reason);
        payload.put("content", generation.text());
        payload.put("durationMs", generation.elapsedMs());
        payload.put("model", generation.model());
        try {
            raw.send("cancelled", payload);
        } catch (IOException | RuntimeException ignored) {
            // Клиент уже отключён: запись в эмиттер игнорируется.
        }
    }

    /** Возвращает статус сообщения по причине отмены. */
    private static MessageStatus cancelledStatus(String reason) {
        return REASON_CLIENT.equals(reason)
                ? MessageStatus.CANCELLED_CLIENT : MessageStatus.CANCELLED_USER;
    }

    /**
     * Сохраняет частичный ответ в сессию: сообщение пользователя (если ещё не
     * сохранено) и ответ с накопленным текстом и статусом. Пустой текст тоже
     * сохраняется — как пометка-статус.
     */
    private void savePartial(String sessionId, String content,
                             GenerationRegistry.Generation generation,
                             TurnState state, MessageStatus status) {
        try {
            AgentSession session = conversations.find(sessionId).orElse(null);
            if (session == null) {
                return;
            }
            if (state.baseMessages >= 0
                    && session.messages().size() > state.baseMessages) {
                // Ход уже сохранён обычным путём: второй раз не пишем.
                return;
            }
            Instant now = Instant.now();
            List<AgentMessage> messages = new ArrayList<>(session.messages());
            if (content != null && !content.isBlank()) {
                boolean alreadySaved = !messages.isEmpty()
                        && messages.get(messages.size() - 1).role() == Role.USER
                        && content.equals(messages.get(messages.size() - 1).content());
                if (!alreadySaved) {
                    messages.add(new AgentMessage(UUID.randomUUID().toString(), Role.USER,
                            content, List.of(), null, null, null, now));
                }
            }
            messages.add(new AgentMessage(UUID.randomUUID().toString(), Role.ASSISTANT,
                    generation.text(), List.of(), null, null, null, now, status));
            String title = session.messages().isEmpty() && "Новый чат".equals(session.title())
                    ? titleFrom(content) : session.title();
            AgentSession updated = new AgentSession(
                    session.id(), title, session.mode(), session.modelId(),
                    session.strategy(), messages, session.facts(), session.summary(),
                    session.summaryThrough(), session.limits(), session.createdAt(), now);
            conversations.save(updated);
        } catch (RuntimeException ignored) {
            // История не должна ронять уже остановленный ход.
        }
    }

    private static String titleFrom(String content) {
        String value = content == null ? "" : content.replaceAll("\\s+", " ").strip();
        if (value.isBlank()) {
            return "Новый чат";
        }
        return value.length() <= 60 ? value : value.substring(0, 60) + "…";
    }

    private static String contentOf(MessageRequest request) {
        return request == null ? null : request.content();
    }

    /** Провайдер активной модели: у облака фаза загрузки не показывается. */
    private String provider() {
        try {
            String value = model.descriptor().provider();
            return value == null || value.isBlank() ? "ollama" : value;
        } catch (RuntimeException e) {
            return "ollama";
        }
    }

    private String modelId() {
        try {
            return model.descriptor().id();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Клиент отключился до завершения хода: отмена с причиной client. */
    private static void clientGone(GenerationRegistry.Generation generation,
                                   AtomicBoolean finished) {
        if (!finished.get()) {
            generation.cancel(REASON_CLIENT);
        }
    }

    /** Payload {@code agent_error}: человеческий текст, код и признак повтора. */
    private static Map<String, Object> errorPayload(RuntimeException e) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("message", message(e));
        if (e instanceof Day29Exception day29Failure) {
            payload.put("code", day29Failure.code());
            payload.put("retryable", false);
        } else if (e instanceof HybridService.HybridException hybridFailure) {
            payload.put("code", hybridFailure.code());
            payload.put("retryable", false);
        } else if (e instanceof ru.pyshkov.huginn.agent.model.ModelException failure) {
            payload.put("code", failure.code().name());
            payload.put("retryable", failure.retryable());
        } else {
            payload.put("code", null);
            payload.put("retryable", false);
        }
        return payload;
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
    private SearchSetup searchSetup(EventSink sink, String ragMode, String ragStrategy,
                                    RagConfig config) {
        SearchMode mode;
        try {
            mode = ragMode == null ? SearchMode.FULL : SearchMode.fromId(ragMode);
        } catch (IllegalArgumentException e) {
            emit(sink, "rag_error", Map.of("message", message(e)));
            return null;
        }
        String rawStrategy = ragStrategy == null ? config.strategy() : ragStrategy;
        String strategy = rawStrategy == null ? "" : rawStrategy.strip();
        if (!STRATEGY_STRUCTURAL.equals(strategy) && !STRATEGY_FIXED.equals(strategy)) {
            emit(sink, "rag_error", Map.of("message", "Неизвестная нарезка RAG: "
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
    private RagRun ragBlock(EventSink sink, String content, String ragMode,
                            String ragStrategy) {
        RagConfig config = rag.config();
        RagSearchPipeline pipeline = rag.pipeline();
        if (pipeline == null) {
            String reason = config == null ? null : config.disabledReason();
            emit(sink, "rag_error", Map.of("message", "RAG-поиск недоступен"
                    + (reason == null || reason.isBlank() ? "" : ": " + reason)));
            return null;
        }
        SearchSetup setup = searchSetup(sink, ragMode, ragStrategy, config);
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
            emit(sink, "rag_error", Map.of("message",
                    "RAG-поиск не удался: " + message(e)));
            return null;
        }

        Map<String, Object> ragPayload = payload(prepared, result, setup.mode(),
                setup.strategy(), setup.collection(), false);
        emit(sink, "rag_context", ragPayload);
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
    private RagRun dialogueBlock(EventSink sink, AgentSession session, String content,
                                 String ragMode, String ragStrategy) {
        RagConfig config = rag.config();
        RagSearchPipeline pipeline = rag.pipeline();
        if (pipeline == null) {
            String reason = config == null ? null : config.disabledReason();
            emit(sink, "rag_error", Map.of("message", "RAG-поиск недоступен"
                    + (reason == null || reason.isBlank() ? "" : ": " + reason)));
            return null;
        }
        SearchSetup setup = searchSetup(sink, ragMode, ragStrategy, config);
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
            emit(sink, "rag_error", Map.of("message",
                    "RAG-поиск не удался: " + message(e)));
            return null;
        }

        boolean memoryQuestion = TaskMemoryQuestion.triggersAnswer(content);
        boolean memoryOnly = result.context().isEmpty() && memoryQuestion && memoryPresent;
        Map<String, Object> ragPayload = payload(prepared, result, setup.mode(),
                setup.strategy(), setup.collection(), memoryOnly);
        emit(sink, "rag_context", ragPayload);
        emit(sink, "rag_restore", restorePayload(content, restored, rawResult, result));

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
    private void emitFinal(EventSink sink, String content) {
        sendEvent(sink, new AgentEvent.TurnFinished(content == null ? "" : content));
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

    /** Пишет событие в поток; обрыв записи означает закрытую вкладку. */
    private void emit(EventSink sink, String name, Object payload) {
        try {
            sink.send(name, payload);
        } catch (IOException e) {
            throw new GenerationCancelledException(REASON_CLIENT, e);
        }
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    private void sendEvent(EventSink sink, AgentEvent event) {
        Map<String, Object> data = new LinkedHashMap<>();
        String name = eventName(event, data);
        emit(sink, name, data);
    }

    /** Имя SSE-события и его payload. Имена прежние, поля только добавляются. */
    private String eventName(AgentEvent event, Map<String, Object> data) {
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
                data.put("model", modelId());
            }
            case AgentEvent.AgentError error -> {
                name = "agent_error";
                data.put("message", error.message());
                data.put("code", error.code());
                data.put("retryable", retryable(error.code()));
            }
        }
        return name;
    }

    /** Повтор без действий пользователя имеет смысл для сетевых отказов. */
    private static boolean retryable(String code) {
        return "STREAM_BROKEN".equals(code) || "TIMEOUT".equals(code)
                || "UNREACHABLE".equals(code);
    }

    /** Состояние хода: отправлен ли финал и был ли уже agent_error. */
    private static final class TurnState {
        private final AtomicBoolean finalSent = new AtomicBoolean(false);
        private final AtomicBoolean errorSent = new AtomicBoolean(false);
        /** Сколько сообщений было в сессии до хода: по нему видно обычное сохранение. */
        private volatile int baseMessages = -1;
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
     * @param requestId   идентификатор запроса клиента для отмены;
     *                    {@code null} — сгенерировать на сервере
     */
    public record MessageRequest(String content, Boolean rag, String ragMode,
                                 String ragStrategy, String requestId) {
    }

    /**
     * Тело запроса отмены.
     *
     * @param reason причина: {@code user} (по умолчанию) или {@code client}
     */
    public record CancelRequest(String reason) {
    }
}
