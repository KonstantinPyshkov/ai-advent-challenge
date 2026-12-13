package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.rag.RagAnswer;
import ru.pyshkov.huginn.agent.rag.RagAnswerProcessor;
import ru.pyshkov.huginn.agent.rag.RagPromptBuilder;
import ru.pyshkov.huginn.agent.rag.RagQuote;
import ru.pyshkov.huginn.agent.rag.RagTurnResult;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;
import ru.pyshkov.huginn.agent.rag.TaskMemoryAnswer;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentRuntime;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.AgentTurnResult;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.Usage;
import ru.pyshkov.huginn.agent.runtime.FactsService;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.agent.runtime.ProfileService;
import ru.pyshkov.huginn.agent.runtime.SummaryService;
import ru.pyshkov.huginn.core.ModelPort;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

public final class AgentService {

    private static final String QUOTE_REPAIR_INSTRUCTION = "Верни только блок «Цитаты:» — "
            + "1–3 дословные цитаты из переданных фрагментов, подтверждающие этот ответ; "
            + "без ответа и без блока источников.";

    /** Один повтор при отказе модели, хотя фрагменты непусты. */
    private static final String REFUSAL_RETRY_INSTRUCTION = "Повтор: фрагменты относятся "
            + "к вопросу. Ответь по найденным фрагментам, даже если ответ подтверждается "
            + "частично. Укажи источники и цитаты. Не возвращай отказ, если хотя бы один "
            + "фрагмент относится к вопросу.";

    private final ConversationStore store;
    private final AgentRuntime runtime;
    private final ModelPort model;
    private final SummaryService summaries;
    private final FactsService facts;
    private final MemoryService memory;
    private final ProfileService profiles;

    public AgentService(ConversationStore store, AgentRuntime runtime, ModelPort model,
                        SummaryService summaries, FactsService facts,
                        MemoryService memory, ProfileService profiles) {
        this.store = store;
        this.runtime = runtime;
        this.model = model;
        this.summaries = summaries;
        this.facts = facts;
        this.memory = memory;
        this.profiles = profiles;
    }

    public AgentTurnResult send(String sessionId, String content, Consumer<AgentEvent> events) {
        return send(sessionId, content, null, events);
    }

    /**
     * Выполняет ход с дополнительным системным блоком (RAG-контекстом).
     *
     * <p>Блок передаётся только в собираемый контекст шага и не сохраняется
     * в сообщения сессии.</p>
     */
    public AgentTurnResult send(String sessionId, String content, String ragBlock,
                                Consumer<AgentEvent> events) {
        AgentSession session = store.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Сессия не найдена: " + sessionId));
        if (session.mode() != model.descriptor().mode()) {
            // Смена модели внутри режима не ломает сессию: LOCAL остаётся LOCAL.
            throw new IllegalStateException(
                    "Сессия создана в режиме " + session.mode()
                            + " (модель " + session.modelId() + "). Текущий режим: "
                            + model.descriptor().mode() + " (модель "
                            + model.descriptor().id() + "). Смена режима модели "
                            + "внутри сессии не поддерживается.");
        }
        if (session.messages().isEmpty() && "Новый чат".equals(session.title())) {
            session = new AgentSession(
                    session.id(), titleFrom(content), session.mode(), session.modelId(),
                    session.strategy(), session.messages(), session.facts(), session.summary(),
                    session.summaryThrough(), session.limits(), session.createdAt(), session.updatedAt());
        }
        profiles.observe(content);
        FactsService.FactsUpdate extracted = facts.update(session, content, events);
        session = extracted.session();
        if (memoryStrategy(session.strategy())) {
            memory.applyExtracted(session.id(), extracted.extracted(),
                    extracted.recordedAt(), events);
        }
        AgentTurnResult result = runtime.run(session, content, ragBlock, events);
        AgentSession updated = summaries.update(result.session(), events);
        store.save(updated);
        return new AgentTurnResult(updated, result.content(), result.usage());
    }

    /**
     * Выполняет RAG-ход: модель получает промпт с источниками и цитатами,
     * backend разбирает сырой ответ, проверяет цитаты по полным чанкам и
     * сохраняет в историю только очищенный ответ.
     *
     * <p>Если первый ответ не отказал, но пришёл без блока цитат, выполняется
     * ровно один целевой quote-only repair на исходной сессии без SSE-событий:
     * модель получает уже готовый ответ и возвращает только цитаты. Ответ и
     * источники берутся из первого ответа, цитаты — из repair. Если цитат нет и
     * в repair, ответ заменяется детерминированным отказом, а причина
     * дописывается в {@code parseError} evidence.</p>
     *
     * @param sessionId идентификатор сессии
     * @param content   вопрос пользователя
     * @param ragPrompt системный промпт с фрагментами
     * @param chunks    полные найденные чанки для сверки
     * @param events    приёмник событий
     * @return результат хода и evidence
     */
    public RagTurnResult sendRag(String sessionId, String content, String ragPrompt,
                                 List<ScoredChunk> chunks, Consumer<AgentEvent> events) {
        return sendRag(sessionId, content, content, ragPrompt, chunks, false, events);
    }

    /**
     * Выполняет RAG-ход и при необходимости заменяет ответ запасным
     * детерминированным ответом из памяти задачи.
     *
     * <p>Если {@code memoryAnswerRequired=true}, а модель не вернула memory-only
     * источники, ответ заменяется текстом и memory-источниками из
     * {@link TaskMemoryAnswer}, причина дописывается в {@code parseError}.
     * Quote-only repair и замена отказом не выполняются, только если все
     * источники ответа — memory (непустой список): пустой список идёт прежним
     * путём.</p>
     *
     * <p>Если модель отказалась, хотя фрагменты непусты, выполняется ровно один
     * повтор на исходной сессии; события повтора не отправляются, при повторном
     * отказе или исключении остаётся первый отказ и причина в
     * {@code parseError}.</p>
     *
     * @param sessionId            идентификатор сессии
     * @param content              вопрос пользователя
     * @param ragPrompt            системный промпт с фрагментами
     * @param chunks               полные найденные чанки для сверки
     * @param memoryAnswerRequired требуется ответ из памяти задачи
     * @param events               приёмник событий
     * @return результат хода и evidence
     */
    public RagTurnResult sendRag(String sessionId, String content, String ragPrompt,
                                 List<ScoredChunk> chunks, boolean memoryAnswerRequired,
                                 Consumer<AgentEvent> events) {
        return sendRag(sessionId, content, content, ragPrompt, chunks,
                memoryAnswerRequired, events);
    }

    /**
     * Выполняет RAG-ход, передавая модели отдельный текст вопроса.
     *
     * <p>В {@code runtime.run} уходит {@code answerContent} (восстановленный из
     * истории вопрос), а факты, память и заголовок сессии строятся по исходному
     * {@code content}. В сохранённой истории последнее user-сообщение заменяется
     * на исходный {@code content}: пользователь видит свою реплику, а ассистент
     * отвечал на восстановленный вопрос. Если {@code answerContent} пуст или
     * равен {@code content}, поведение прежнее.</p>
     *
     * @param sessionId            идентификатор сессии
     * @param content              исходная реплика пользователя (идёт в историю и факты)
     * @param answerContent        текст вопроса для модели (восстановленный вопрос)
     * @param ragPrompt            системный промпт с фрагментами
     * @param chunks               полные найденные чанки для сверки
     * @param memoryAnswerRequired требуется ответ из памяти задачи
     * @param events               приёмник событий
     * @return результат хода и evidence
     */
    public RagTurnResult sendRag(String sessionId, String content, String answerContent,
                                 String ragPrompt, List<ScoredChunk> chunks,
                                 boolean memoryAnswerRequired, Consumer<AgentEvent> events) {
        AgentSession session = requireSession(sessionId);
        session = withTitle(session, content);
        profiles.observe(content);
        FactsService.FactsUpdate extracted = facts.update(session, content, events);
        session = extracted.session();
        if (memoryStrategy(session.strategy())) {
            memory.applyExtracted(session.id(), extracted.extracted(),
                    extracted.recordedAt(), events);
        }
        String question = answerContent == null || answerContent.isBlank()
                ? content : answerContent;
        AgentTurnResult result = withUserContent(
                runtime.run(session, question, ragPrompt, events, true), content);
        String raw = lastAssistantContent(result);
        RagAnswerProcessor processor = new RagAnswerProcessor();
        RagAnswer answer = processor.process(raw, chunks);

        if (answer.refusal() && chunks != null && !chunks.isEmpty()) {
            // Один повтор на исходной сессии: модель иногда отказывается, хотя
            // контекст непуст. События повтора не эмитятся, при неудаче
            // остаётся первый отказ и причина в parseError.
            String retryError = null;
            try {
                AgentTurnResult retryResult = withUserContent(runtime.run(session, question,
                        refusalRetryPrompt(ragPrompt), event -> {
                        }, true), content);
                String retryRaw = lastAssistantContent(retryResult);
                RagAnswer retried = processor.process(retryRaw, chunks);
                if (!retried.refusal()) {
                    result = retryResult;
                    raw = retryRaw;
                    answer = retried;
                } else {
                    retryError = mergeParseErrors(
                            "Повтор при отказе снова дал отказ.", retried.parseError());
                }
            } catch (RuntimeException e) {
                retryError = "Повтор при отказе завершился ошибкой: " + message(e);
            }
            if (retryError != null) {
                answer = withParseNote(answer, retryError);
            }
        }

        if (!answer.refusal() && !answer.quotesPresent() && !answer.memoryOnlySources()) {
            RagAnswer repairAnswer = null;
            String repairError = null;
            try {
                // Quote-only repair идёт на исходной сессии (до первого ответа)
                // и без SSE: события первого ответа уже ушли, финальный clean
                // отдаст контроллер.
                AgentTurnResult repairResult = runtime.run(session, question,
                        quoteRepairPrompt(ragPrompt, answer.answer()), event -> {
                        }, true);
                repairAnswer = processor.process(lastAssistantContent(repairResult), chunks);
            } catch (RuntimeException e) {
                repairError = "Целевой quote-only повтор завершился ошибкой: " + message(e);
            }
            List<RagQuote> quotes = repairAnswer == null ? List.of()
                    : repairAnswer.quotes().stream()
                            .filter(quote -> !quote.text().isBlank())
                            .toList();
            if (!quotes.isEmpty()) {
                int verified = (int) quotes.stream().filter(RagQuote::verified).count();
                answer = new RagAnswer(
                        answer.answer(), false, "", answer.sources(), quotes,
                        verified, quotes.size() - verified, answer.sourcesPresent(),
                        true, mergeParseErrors(answer.parseError(),
                        repairAnswer == null ? "" : repairAnswer.parseError()));
            } else {
                String note = repairError == null
                        ? "Целевой quote-only повтор не дал цитат; ответ заменён отказом."
                        : repairError;
                answer = withParseNote(RagAnswer.refusal(
                        RagPromptBuilder.CITATIONS_REFUSAL, "no-answer"), note);
            }
        }

        if (memoryAnswerRequired && !answer.memoryOnlySources()) {
            TaskMemoryAnswer.Answer fallback = taskMemoryAnswer(session.id());
            if (fallback != null && !fallback.text().isBlank()) {
                String note = "Ответ заменён запасным ответом из памяти задачи: "
                        + "модель не вернула источники памяти.";
                answer = new RagAnswer(fallback.text(), false, "", fallback.sources(),
                        List.of(), 0, 0, !fallback.sources().isEmpty(), false,
                        mergeParseErrors(answer.parseError(), note));
            }
        }

        AgentSession updated = replaceLastAssistant(result.session(), raw, answer.answer());
        updated = summaries.update(updated, events);
        store.save(updated);
        return new RagTurnResult(
                new AgentTurnResult(updated, answer.answer(), result.usage()), answer);
    }

    private static String quoteRepairPrompt(String ragPrompt, String answer) {
        String base = ragPrompt == null ? "" : ragPrompt;
        String previous = answer == null || answer.isBlank() ? "—" : answer;
        String instruction = "Ты уже дал ответ: " + previous + ". " + QUOTE_REPAIR_INSTRUCTION;
        return base.isBlank() ? instruction : base + "\n\n" + instruction;
    }

    private static String refusalRetryPrompt(String ragPrompt) {
        String base = ragPrompt == null ? "" : ragPrompt;
        return base.isBlank()
                ? REFUSAL_RETRY_INSTRUCTION
                : base + "\n\n" + REFUSAL_RETRY_INSTRUCTION;
    }

    private static String mergeParseErrors(String first, String second) {
        String left = first == null ? "" : first.strip();
        String right = second == null ? "" : second.strip();
        if (left.isEmpty()) {
            return right;
        }
        if (right.isEmpty() || right.equals(left)) {
            return left;
        }
        return left + "; " + right;
    }

    private static RagAnswer withParseNote(RagAnswer answer, String note) {
        String parseError = answer.parseError().isBlank()
                ? note : answer.parseError() + "; " + note;
        return new RagAnswer(answer.answer(), answer.refusal(), answer.refusalReason(),
                answer.sources(), answer.quotes(), answer.verifiedCount(),
                answer.unverifiedCount(), answer.sourcesPresent(), answer.quotesPresent(),
                parseError);
    }

    private static String message(RuntimeException e) {
        String value = e.getMessage();
        return value == null || value.isBlank() ? e.getClass().getSimpleName() : value;
    }

    /**
     * Сохраняет детерминированный отказ без вызова модели.
     *
     * <p>События не эмитятся: их отдаёт контроллер, который знает причину
     * отказа. Facts и memory для отказа не обновляются.</p>
     *
     * @param sessionId идентификатор сессии
     * @param content   вопрос пользователя
     * @param answer    текст отказа
     * @param reason    {@code no-answer} или {@code threshold}
     * @param events    приёмник событий (не используется)
     * @return результат хода и evidence отказа
     */
    public RagTurnResult sendFixed(String sessionId, String content, String answer,
                                   String reason, Consumer<AgentEvent> events) {
        AgentSession session = requireSession(sessionId);
        session = withTitle(session, content);
        profiles.observe(content);
        String question = content == null ? "" : content;
        String refusal = answer == null ? "" : answer;
        Instant now = Instant.now();
        List<AgentMessage> messages = new ArrayList<>(session.messages());
        messages.add(new AgentMessage(UUID.randomUUID().toString(), Role.USER, question,
                List.of(), null, null, null, now));
        messages.add(new AgentMessage(UUID.randomUUID().toString(), Role.ASSISTANT, refusal,
                List.of(), null, null, null, now));
        AgentSession updated = new AgentSession(
                session.id(), session.title(), session.mode(), session.modelId(),
                session.strategy(), messages, session.facts(), session.summary(),
                session.summaryThrough(), session.limits(), session.createdAt(), now);
        // Отказ по порогу не должен вызывать вспомогательную модель через
        // summaries.update: сохраняем сессию напрямую.
        store.save(updated);
        return new RagTurnResult(
                new AgentTurnResult(updated, refusal, new Usage(0, 0, null, 0L)),
                RagAnswer.refusal(refusal, reason));
    }

    /**
     * Сохраняет ход режима оптимизации локальной LLM (День 29).
     *
     * <p>В отличие от обычного хода не извлекает факты, не трогает память,
     * резюме и профиль и не вызывает модель. Заголовок пустой сессии
     * заменяется на «Оптимизация локальной LLM»; usage ассистента содержит
     * метрики модели для бейджа истории.</p>
     *
     * @param sessionId идентификатор сессии
     * @param question  текст вопроса пользователя
     * @param answer    очищенный ответ ассистента
     * @param usage     расход и метрики ответа или {@code null}
     * @return сохранённая сессия
     */
    public AgentSession saveDay29Turn(String sessionId, String question, String answer,
                                      Usage usage) {
        AgentSession session = store.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Сессия не найдена: "
                        + sessionId));
        Instant now = Instant.now();
        String userText = question == null ? "" : question;
        String assistantText = answer == null ? "" : answer;
        List<AgentMessage> messages = new ArrayList<>(session.messages());
        messages.add(new AgentMessage(UUID.randomUUID().toString(), Role.USER, userText,
                List.of(), null, null, null, now));
        messages.add(new AgentMessage(UUID.randomUUID().toString(), Role.ASSISTANT,
                assistantText, List.of(), null, null, usage, now));
        String title = messages.size() == 2 && "Новый чат".equals(session.title())
                ? "Оптимизация локальной LLM" : session.title();
        AgentSession updated = new AgentSession(
                session.id(), title, session.mode(), session.modelId(),
                session.strategy(), messages, session.facts(), session.summary(),
                session.summaryThrough(), session.limits(), session.createdAt(), now);
        store.save(updated);
        return updated;
    }

    /**
     * Сохраняет ход гибридного режима (День 30).
     *
     * <p>Копия {@link #saveDay29Turn}: не извлекает факты, не трогает память,
     * резюме и профиль и не вызывает модель. Заголовок пустой сессии
     * заменяется на «Гибрид: локально + облако»; usage содержит метрики
     * ответа для бейджа истории.</p>
     *
     * @param sessionId идентификатор сессии
     * @param question  текст сообщения пользователя
     * @param answer    ответ ассистента
     * @param usage     расход и метрики ответа или {@code null}
     * @return сохранённая сессия
     */
    public AgentSession saveHybridTurn(String sessionId, String question, String answer,
                                       Usage usage) {
        AgentSession session = store.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Сессия не найдена: "
                        + sessionId));
        Instant now = Instant.now();
        String userText = question == null ? "" : question;
        String assistantText = answer == null ? "" : answer;
        List<AgentMessage> messages = new ArrayList<>(session.messages());
        messages.add(new AgentMessage(UUID.randomUUID().toString(), Role.USER, userText,
                List.of(), null, null, null, now));
        messages.add(new AgentMessage(UUID.randomUUID().toString(), Role.ASSISTANT,
                assistantText, List.of(), null, null, usage, now));
        String title = messages.size() == 2 && "Новый чат".equals(session.title())
                ? "Гибрид: локально + облако" : session.title();
        AgentSession updated = new AgentSession(
                session.id(), title, session.mode(), session.modelId(),
                session.strategy(), messages, session.facts(), session.summary(),
                session.summaryThrough(), session.limits(), session.createdAt(), now);
        store.save(updated);
        return updated;
    }

    /**
     * Обновляет факты и память без ответа модели и без summary.
     *
     * <p>Используется на пути отказа RAG, когда контекст пуст: память должна
     * получить извлечённые факты до сохранения детерминированного отказа.
     * Модель-ответ не вызывается; применяется только извлечение фактов и
     * {@code memory.applyExtracted} для стратегий {@code memory}/{@code dialogue}.</p>
     *
     * @param sessionId идентификатор сессии
     * @param content   сообщение пользователя
     * @return сохранённая сессия без новых сообщений
     */
    public AgentSession observe(String sessionId, String content) {
        AgentSession session = requireSession(sessionId);
        session = withTitle(session, content);
        profiles.observe(content);
        FactsService.FactsUpdate extracted = facts.update(session, content, event -> {
        });
        session = extracted.session();
        if (memoryStrategy(session.strategy()) && memory != null) {
            memory.applyExtracted(session.id(), extracted.extracted(),
                    extracted.recordedAt(), event -> {
                    });
        }
        store.save(session);
        return session;
    }

    private static boolean memoryStrategy(String strategy) {
        return "memory".equals(strategy) || "dialogue".equals(strategy);
    }

    private TaskMemoryAnswer.Answer taskMemoryAnswer(String sessionId) {
        return memory == null ? null : new TaskMemoryAnswer(memory).build(sessionId);
    }

    private AgentSession requireSession(String sessionId) {
        AgentSession session = store.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Сессия не найдена: " + sessionId));
        if (session.mode() != model.descriptor().mode()) {
            // Смена модели внутри режима не ломает сессию: LOCAL остаётся LOCAL.
            throw new IllegalStateException(
                    "Сессия создана в режиме " + session.mode()
                            + " (модель " + session.modelId() + "). Текущий режим: "
                            + model.descriptor().mode() + " (модель "
                            + model.descriptor().id() + "). Смена режима модели "
                            + "внутри сессии не поддерживается.");
        }
        return session;
    }

    private static AgentSession withTitle(AgentSession session, String content) {
        if (session.messages().isEmpty() && "Новый чат".equals(session.title())) {
            return new AgentSession(
                    session.id(), titleFrom(content), session.mode(), session.modelId(),
                    session.strategy(), session.messages(), session.facts(), session.summary(),
                    session.summaryThrough(), session.limits(), session.createdAt(),
                    session.updatedAt());
        }
        return session;
    }

    private static String lastAssistantContent(AgentTurnResult result) {
        List<AgentMessage> messages = result.session().messages();
        for (int index = messages.size() - 1; index >= 0; index--) {
            AgentMessage message = messages.get(index);
            if (message.role() == Role.ASSISTANT) {
                return message.content() == null ? "" : message.content();
            }
        }
        return result.content() == null ? "" : result.content();
    }

    private static AgentSession replaceLastAssistant(AgentSession session, String raw,
                                                     String clean) {
        if (clean == null || clean.equals(raw)) {
            return session;
        }
        List<AgentMessage> messages = new ArrayList<>(session.messages());
        for (int index = messages.size() - 1; index >= 0; index--) {
            AgentMessage message = messages.get(index);
            if (message.role() != Role.ASSISTANT) {
                continue;
            }
            messages.set(index, new AgentMessage(
                    message.id(), Role.ASSISTANT, clean, message.toolCalls(),
                    message.toolCallId(), message.toolName(), message.usage(),
                    message.createdAt(), message.status()));
            return new AgentSession(
                    session.id(), session.title(), session.mode(), session.modelId(),
                    session.strategy(), messages, session.facts(), session.summary(),
                    session.summaryThrough(), session.limits(), session.createdAt(),
                    Instant.now());
        }
        return session;
    }

    /**
     * Возвращает исходную реплику в последнее user-сообщение результата.
     *
     * <p>Модель могла отвечать на восстановленный вопрос, но в историю и UI
     * должна попасть реплика пользователя как он её написал.</p>
     */
    private static AgentTurnResult withUserContent(AgentTurnResult result, String content) {
        AgentSession session = result.session();
        String original = content == null ? "" : content;
        List<AgentMessage> messages = new ArrayList<>(session.messages());
        for (int index = messages.size() - 1; index >= 0; index--) {
            AgentMessage message = messages.get(index);
            if (message.role() != Role.USER) {
                continue;
            }
            if (original.equals(message.content())) {
                return result;
            }
            messages.set(index, new AgentMessage(
                    message.id(), Role.USER, original, message.toolCalls(),
                    message.toolCallId(), message.toolName(), message.usage(),
                    message.createdAt(), message.status()));
            AgentSession updated = new AgentSession(
                    session.id(), session.title(), session.mode(), session.modelId(),
                    session.strategy(), messages, session.facts(), session.summary(),
                    session.summaryThrough(), session.limits(), session.createdAt(),
                    Instant.now());
            return new AgentTurnResult(updated, result.content(), result.usage());
        }
        return result;
    }

    private static String titleFrom(String content) {
        String value = content == null ? "" : content.replaceAll("\\s+", " ").strip();
        if (value.isBlank()) {
            return "Новый чат";
        }
        return value.length() <= 60 ? value : value.substring(0, 60) + "…";
    }
}
