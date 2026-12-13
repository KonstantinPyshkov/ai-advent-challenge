package ru.pyshkov.huginn.agent.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import ru.pyshkov.huginn.agent.catalog.ToolBinding;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.catalog.ToolInvoker;
import ru.pyshkov.huginn.agent.pipeline.PipelineDefinition;
import ru.pyshkov.huginn.agent.model.ModelException;
import ru.pyshkov.huginn.agent.pipeline.PipelineStep;
import ru.pyshkov.huginn.core.GenerationCancelledException;
import ru.pyshkov.huginn.agent.pipeline.PipelineTurn;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentRuntime;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.AgentSettings;
import ru.pyshkov.huginn.core.AgentTurnResult;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.ToolCall;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.Usage;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

public final class DefaultAgentRuntime implements AgentRuntime {

    private static final String DEFAULT_SYSTEM_PROMPT = """
            Ты Huginn — локальный веб-агент с инструментами.
            Твоё имя — Huginn. Если пользователь спрашивает, как тебя зовут,
            отвечай: «Меня зовут Huginn».
            Если пользователь говорит «меня зовут …» или спрашивает
            «как меня зовут?», речь идёт о пользователе, а не о тебе.
            Не называй себя языковой моделью, Ollama или именем модели.
            Используй инструменты для времени, арифметики, времени в городе и,
            если включён режим задачи, для работы с её состоянием.
            Не выдумывай время, города, вычисления и результаты инструментов.
            Любую арифметику выполняй только через инструмент calculator,
            даже сложение и умножение: не считай в уме.
            Курсы из инструмента get_rate называй «курс ЦБ РФ на <дата>»,
            а не «курс ЦБ США» и не «курс доллара США».
            Если спрашивают, какие инструменты доступны, перечисли их имена
            через запятую без пояснений и без разбивки на группы.
            Если спрашивают, какие MCP-серверы подключены и какие у них методы,
            обязательно перечисли серверы и все их методы по серверам; это не
            считается нарушением краткости.
            Если инструмент вернул ошибку, сообщи об этом пользователю.
            Если включён режим задачи, его этап, шаг и ожидаемое действие даны
            в системном блоке состояния задачи. Заполняй анкету только явными
            ответами пользователя через task_survey, план — через task_plan,
            результат — через task_result, паузу — через task_pause. Не
            придумывай отсутствующие ответы: попроси их у пользователя.
            Переходи на следующий этап через task_transition только после
            явной просьбы пользователя. Для DONE нужен confirm=true и только
            после успешной проверки. Не перескакивай этапы и не завершай
            задачу без проверки. Если сервер отклонил переход, объясни причину
            и не повторяй его вслепую. Пользователь может подтвердить переход
            кнопкой в правой панели. Вне режима задачи инструменты задачи
            не вызывай. Если в системном блоке задан процесс из шагов
            инструментов, выполняй на один запрос ровно один шаг и не переходи
            к следующему без новой просьбы пользователя. После получения
            результата инструмента сформулируй ответ.
            """;

    private static final String SHORT_ANSWER_CLAUSE = """
            Формат ответа обязателен: 1–2 коротких предложения, не более 280
            символов. Без заголовков, без Markdown, без списков, таблиц и
            блоков кода. Не повторяй вопрос и не пересказывай правила и
            состояние задачи. При отказе назови причину одной фразой и предложи
            альтернативу. Если пользователь явно просит подробный разбор, можно
            до 5 предложений, но без заголовков и длинных перечислений.
            Исключение — вопрос о подключённых MCP-серверах и методах: обязательно
            перечисли серверы и все их методы по серверам.
            """;

    /**
     * Глобальный системный промпт с учётом настройки краткости.
     * answer-style=short — короткие ответы, detailed — без ограничения.
     */
    public static String systemPrompt(String answerStyle) {
        if (answerStyle == null || !"short".equalsIgnoreCase(answerStyle.strip())) {
            return DEFAULT_SYSTEM_PROMPT;
        }
        return DEFAULT_SYSTEM_PROMPT + "\n" + SHORT_ANSWER_CLAUSE;
    }

    /**
     * Убирает из системного промпта клаузу краткости для RAG-ответов с
     * обязательными источниками и цитатами.
     */
    static String withoutShortAnswerClause(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            return DEFAULT_SYSTEM_PROMPT;
        }
        String cleaned = prompt.replace(SHORT_ANSWER_CLAUSE.strip(), "").strip();
        return cleaned.isBlank() ? DEFAULT_SYSTEM_PROMPT : cleaned;
    }

    private final ModelPort model;
    private final ToolCatalog tools;
    private final ToolInvoker invoker = new ToolInvoker();
    private final Clock clock;
    private final String systemPrompt;
    private final String detailedSystemPrompt;
    private final AgentSettings settings;
    private final MemoryService memory;
    private final ProfileService profile;
    private final TaskService tasks;
    private final InvariantService invariants;
    private final int maxAnswerChars;
    private final PipelineDefinition pipeline;

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools) {
        this(model, tools, Clock.systemDefaultZone(), DEFAULT_SYSTEM_PROMPT,
                AgentSettings.defaults());
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, Clock clock) {
        this(model, tools, clock, DEFAULT_SYSTEM_PROMPT, AgentSettings.defaults());
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, AgentSettings settings) {
        this(model, tools, Clock.systemDefaultZone(), DEFAULT_SYSTEM_PROMPT, settings, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, AgentSettings settings,
                               MemoryService memory) {
        this(model, tools, Clock.systemDefaultZone(), DEFAULT_SYSTEM_PROMPT, settings, memory);
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, AgentSettings settings,
                               MemoryService memory, ProfileService profile) {
        this(model, tools, Clock.systemDefaultZone(), DEFAULT_SYSTEM_PROMPT, settings,
                memory, profile, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, AgentSettings settings,
                               MemoryService memory, ProfileService profile, TaskService tasks) {
        this(model, tools, Clock.systemDefaultZone(), DEFAULT_SYSTEM_PROMPT, settings,
                memory, profile, tasks);
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, Clock clock,
                               String systemPrompt) {
        this(model, tools, clock, systemPrompt, AgentSettings.defaults());
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, Clock clock,
                               String systemPrompt, AgentSettings settings) {
        this(model, tools, clock, systemPrompt, settings, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, Clock clock,
                               String systemPrompt, AgentSettings settings,
                               MemoryService memory) {
        this(model, tools, clock, systemPrompt, settings, memory, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, Clock clock,
                               String systemPrompt, AgentSettings settings,
                               MemoryService memory, ProfileService profile) {
        this(model, tools, clock, systemPrompt, settings, memory, profile, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, Clock clock,
                               String systemPrompt, AgentSettings settings,
                               MemoryService memory, ProfileService profile,
                               TaskService tasks) {
        this(model, tools, clock, systemPrompt, settings, memory, profile, tasks, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, Clock clock,
                               String systemPrompt, AgentSettings settings,
                               MemoryService memory, ProfileService profile,
                               TaskService tasks, InvariantService invariants) {
        this(model, tools, clock, systemPrompt, settings, memory, profile, tasks,
                invariants, 0);
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, Clock clock,
                               String systemPrompt, AgentSettings settings,
                               MemoryService memory, ProfileService profile,
                               TaskService tasks, InvariantService invariants,
                               int maxAnswerChars) {
        this(model, tools, clock, systemPrompt, settings, memory, profile, tasks,
                invariants, maxAnswerChars, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolCatalog tools, Clock clock,
                               String systemPrompt, AgentSettings settings,
                               MemoryService memory, ProfileService profile,
                               TaskService tasks, InvariantService invariants,
                               int maxAnswerChars, PipelineDefinition pipeline) {
        this.model = model;
        this.tools = tools;
        this.clock = clock;
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt.strip();
        this.detailedSystemPrompt = withoutShortAnswerClause(this.systemPrompt);
        this.settings = settings == null ? AgentSettings.defaults() : settings;
        this.memory = memory;
        this.profile = profile;
        this.tasks = tasks;
        this.invariants = invariants;
        this.maxAnswerChars = Math.max(0, maxAnswerChars);
        this.pipeline = pipeline;
    }

    @Override
    public AgentTurnResult run(AgentSession session, String userMessage, Consumer<AgentEvent> events) {
        return run(session, userMessage, null, events);
    }

    @Override
    public AgentTurnResult run(AgentSession session, String userMessage,
                               String extraSystemBlock, Consumer<AgentEvent> events) {
        return run(session, userMessage, extraSystemBlock, events, false);
    }

    @Override
    public AgentTurnResult run(AgentSession session, String userMessage,
                               String extraSystemBlock, Consumer<AgentEvent> events,
                               boolean preserveFormat) {
        String prompt = preserveFormat ? detailedSystemPrompt : systemPrompt;
        events.accept(new AgentEvent.TurnStarted(session.id()));
        List<AgentMessage> messages = new ArrayList<>(session.messages());
        messages.add(new AgentMessage(
                UUID.randomUUID().toString(), Role.USER, userMessage, List.of(), null,
                null, null, Instant.now(clock)));

        PipelineTurn turn = startTurn(session);
        boolean pipelineReady = turn != null && pipelineReady(turn.definition());
        int toolCalls = 0;
        Usage total = new Usage(0, 0, null, 0L);
        boolean finished = false;

        try {
            for (int step = 0; step < session.limits().maxSteps(); step++) {
                List<AgentMessage> context = new ArrayList<>();
                if (!prompt.isBlank()) {
                    context.add(new AgentMessage(
                            "system", Role.SYSTEM, prompt, List.of(), null, null,
                            null, Instant.now(clock)));
                }
                if (extraSystemBlock != null && !extraSystemBlock.isBlank()) {
                    context.add(new AgentMessage(
                            "rag-context", Role.SYSTEM, extraSystemBlock, List.of(), null, null,
                            null, Instant.now(clock)));
                }
                switch (session.strategy()) {
                    case "summary" -> {
                        if (session.summaryThrough() > 0 && session.summary() != null
                                && !session.summary().isBlank()) {
                            context.add(new AgentMessage(
                                    "summary", Role.SYSTEM,
                                    "Сжатый контекст предыдущего диалога:\n" + session.summary(),
                                    List.of(), null, null, null, Instant.now(clock)));
                        }
                        int from = Math.min(session.summaryThrough(), messages.size());
                        context.addAll(messages.subList(from, messages.size()));
                    }
                    case "sliding" -> context.addAll(recentMessages(messages, settings.windowSize()));
                    case "memory", "dialogue" -> {
                        if (memory != null) {
                            String block = memory.block(session);
                            if (!block.isBlank()) {
                                context.add(new AgentMessage(
                                        "memory", Role.SYSTEM, block, List.of(), null, null,
                                        null, Instant.now(clock)));
                            }
                        }
                        context.addAll(recentMessages(messages, settings.windowSize()));
                    }
                    case "facts" -> {
                        if (!session.facts().isEmpty()) {
                            StringBuilder block = new StringBuilder("Известные факты:\n");
                            session.facts().forEach((key, value) ->
                                    block.append("- ").append(key).append(": ").append(value).append('\n'));
                            context.add(new AgentMessage(
                                    "facts", Role.SYSTEM, block.toString(), List.of(),
                                    null, null, null, Instant.now(clock)));
                        }
                        context.addAll(recentMessages(messages, settings.windowSize()));
                    }
                    default -> context.addAll(messages);
                }
                if (profile != null) {
                    context.add(new AgentMessage(
                            "profile", Role.SYSTEM, profile.block(), List.of(), null, null,
                            null, Instant.now(clock)));
                }
                if (tasks != null && tasks.isEnabled(session.id())) {
                    context.add(new AgentMessage(
                            "task", Role.SYSTEM, tasks.block(session.id()), List.of(), null, null,
                            null, Instant.now(clock)));
                }
                if (invariants != null) {
                    String block = invariants.contextBlock(session.id());
                    if (!block.isBlank()) {
                        context.add(new AgentMessage(
                                "invariants", Role.SYSTEM, block, List.of(), null, null,
                                null, Instant.now(clock)));
                    }
                }
                if (turn != null) {
                    String block = pipelineBlock(turn, pipelineReady);
                    if (!block.isBlank()) {
                        context.add(new AgentMessage(
                                "pipeline", Role.SYSTEM, block, List.of(), null, null,
                                null, Instant.now(clock)));
                    }
                }
                String toolStatus = tools.statusBlock();
                if (!toolStatus.isBlank()) {
                    context.add(new AgentMessage(
                            "tools-status", Role.SYSTEM, toolStatus, List.of(), null, null,
                            null, Instant.now(clock)));
                }
                String toolCatalog = tools.catalogBlock();
                if (!toolCatalog.isBlank()) {
                    context.add(new AgentMessage(
                            "mcp-catalog", Role.SYSTEM,
                            "Список MCP-серверов и методов. Если пользователь спрашивает, "
                                    + "что подключено, перечисли все строки списка без "
                                    + "сокращений.\n" + toolCatalog,
                            List.of(), null, null, null, Instant.now(clock)));
                }

                int limit = model.descriptor().contextLimit() == null
                        ? 0 : model.descriptor().contextLimit();
                int estimated = TokenEstimator.estimate(context) + settings.maxOutputTokens();
                if (limit > 0 && estimated > limit) {
                    events.accept(new AgentEvent.ContextWarning(estimated, limit));
                }

                boolean taskEnabled = tasks != null && tasks.isEnabled(session.id());
                ChatCommand command = new ChatCommand(
                        context, tools.specs(taskEnabled), settings.temperature(),
                        settings.maxOutputTokens(), false, List.of(), "chat");
                ChatResult result;
                try {
                    result = model.chat(command, events);
                } catch (GenerationCancelledException e) {
                    // Отмена — не ошибка модели: agent_error не отправляем.
                    throw e;
                } catch (RuntimeException e) {
                    events.accept(new AgentEvent.AgentError(e.getMessage(), failureCode(e)));
                    throw e;
                }

                total = add(total, result.usage());
                AgentMessage assistant = new AgentMessage(
                        UUID.randomUUID().toString(), Role.ASSISTANT,
                        result.content() == null ? "" : result.content(),
                        result.toolCalls(), null, null, result.usage(), Instant.now(clock));
                messages.add(assistant);

                if (result.toolCalls().isEmpty()) {
                    if (assistant.content().isBlank()) {
                        String message = "length".equalsIgnoreCase(result.finishReason())
                                ? "Модель исчерпала лимит вывода (" + settings.maxOutputTokens()
                                  + " токенов) до формирования ответа."
                                : "Модель вернула пустой ответ";
                        events.accept(new AgentEvent.AgentError(message));
                        throw new IllegalStateException(message);
                    }
                    String finalContent = assistant.content();
                    boolean blocked = false;
                    if (invariants != null) {
                        GuardResult guard = invariants.guard(session.id(), finalContent);
                        if (guard.blocked()) {
                            finalContent = guard.content();
                            blocked = true;
                            events.accept(new AgentEvent.InvariantBlocked(
                                    guard.titles(), guard.count()));
                        }
                    }
                    if (!blocked && !preserveFormat) {
                        finalContent = brief(finalContent);
                    }
                    if (turn != null) {
                        finalContent = turn.honest(finalContent);
                        if (!turn.line().isBlank()) {
                            finalContent = turn.line() + "\n\n" + finalContent;
                        }
                    }
                    if (asksMcpCatalog(userMessage)) {
                        String catalog = tools.catalogBlock();
                        if (!catalog.isBlank() && !catalogListed(finalContent, catalog)) {
                            finalContent = catalog + "\n" + finalContent;
                        }
                    }
                    if (!finalContent.equals(assistant.content())) {
                        messages.set(messages.size() - 1, new AgentMessage(
                                assistant.id(), Role.ASSISTANT, finalContent, List.of(),
                                null, null, result.usage(), assistant.createdAt()));
                    }
                    emitPipeline(turn, events);
                    events.accept(new AgentEvent.TurnFinished(finalContent));
                    finished = true;
                    AgentSession updated = updated(session, messages);
                    return new AgentTurnResult(updated, finalContent, total);
                }

                for (ToolCall call : result.toolCalls()) {
                    if (++toolCalls > session.limits().maxToolCalls()) {
                        events.accept(new AgentEvent.AgentError("Превышен лимит вызовов инструментов"));
                        throw new IllegalStateException("Превышен лимит вызовов инструментов");
                    }
                    events.accept(new AgentEvent.ToolCallRequested(call));
                    ToolResult toolResult = execute(call, session, userMessage, turn);
                    events.accept(new AgentEvent.ToolResultReady(toolResult));
                    emitPipeline(turn, events);
                    messages.add(new AgentMessage(
                            UUID.randomUUID().toString(), Role.TOOL,
                            toolResult.content(), List.of(), toolResult.toolCallId(),
                            toolResult.toolName(), null, Instant.now(clock)));
                }
            }

            events.accept(new AgentEvent.AgentError("Превышен лимит шагов агента"));
            throw new IllegalStateException("Превышен лимит шагов агента");
        } catch (RuntimeException e) {
            if (turn != null) {
                turn.interrupted(e.getMessage());
            }
            throw e;
        } finally {
            if (turn != null && !finished) {
                emitPipeline(turn, events);
            }
        }
    }

    /** Вопрос о составе MCP: ответ гарантированно дополняется списком каталога. */
    private static boolean asksMcpCatalog(String message) {
        return message != null && message.matches(
                "(?is).*(?:MCP.*(?:сервер|метод)|(?:сервер|метод).*MCP).*");
    }

    /** Все серверы и методы каталога действительно есть в ответе. */
    private static boolean catalogListed(String content, String catalog) {
        for (String line : catalog.split("\n")) {
            String trimmed = line.strip();
            int colon = trimmed.indexOf(':');
            if (!trimmed.startsWith("- ") || colon < 0) {
                continue;
            }
            String server = trimmed.substring(2, colon).strip();
            if (!content.contains(server)) {
                return false;
            }
            String methods = trimmed.substring(colon + 1);
            for (String method : methods.split(",")) {
                if (!content.contains(method.strip())) {
                    return false;
                }
            }
        }
        return true;
    }

    private PipelineTurn startTurn(AgentSession session) {
        return pipeline == null || pipeline.empty()
                ? null : PipelineTurn.resume(pipeline, session.messages());
    }

    private boolean pipelineReady(PipelineDefinition definition) {
        for (PipelineStep step : definition.steps()) {
            ToolBinding binding = tools.find(step.tool()).orElse(null);
            if (binding == null || !definition.server().equals(binding.source())) {
                return false;
            }
        }
        return true;
    }

    private static String pipelineBlock(PipelineTurn turn, boolean ready) {
        PipelineDefinition definition = turn.definition();
        String title = definition.title().isBlank() ? definition.id() : definition.title();
        if (!ready) {
            return "Процесс «" + title + "» недоступен: сервер «" + definition.server()
                    + "» не подключён. Не выдумывай результат.";
        }
        StringBuilder steps = new StringBuilder();
        for (PipelineStep step : definition.steps()) {
            if (!steps.isEmpty()) {
                steps.append(" → ");
            }
            steps.append(step.tool());
        }
        return "Процесс «" + title + "»: " + steps + ".\n"
                + "На один запрос выполняй ровно один шаг процесса. Не выполняй "
                + "следующий шаг без новой просьбы пользователя.\n"
                + "После шага с canProceed=false остановись, назови шаг и причину "
                + "и не вызывай следующие.\n"
                + "Данные и служебные аргументы (process, limit, parentStepId) передаёт "
                + "приложение: не передавай их и не придумывай.";
    }

    private static void emitPipeline(PipelineTurn turn, Consumer<AgentEvent> events) {
        if (turn != null && turn.hasOutput()) {
            events.accept(new AgentEvent.PipelineUpdated(turn.snapshot()));
        }
    }

    /**
     * Жёсткий предел длины для режима кратких ответов. Режется по границе
     * предложения, чтобы не обрывать мысль посередине.
     */
    private String brief(String content) {
        if (maxAnswerChars <= 0 || content == null) {
            return content == null ? "" : content;
        }
        String text = stripMarkup(content.strip());
        if (text.length() <= maxAnswerChars) {
            return text;
        }
        int cut = Math.max(text.lastIndexOf(". ", maxAnswerChars),
                text.lastIndexOf("! ", maxAnswerChars));
        cut = Math.max(cut, text.lastIndexOf("? ", maxAnswerChars));
        if (cut < maxAnswerChars / 2) {
            return text.substring(0, maxAnswerChars).strip() + "…";
        }
        return text.substring(0, cut + 1).strip() + "…";
    }

    /**
     * UI показывает ответ как текст, поэтому в коротком режиме убираем
     * Markdown-заголовки, жирный шрифт и блоки кода: они занимают место,
     * но не рендерятся.
     */
    private static String stripMarkup(String content) {
        String original = content;
        String text = content.replaceAll("(?s)```.*?```", " ");
        text = text.replaceAll("(?m)^#{1,6}\\s*", "");
        // Модель часто ставит ** без пробела перед числом: «стоит**411366 ₽**».
        // Заменяем маркеры на пробел, иначе слова слипаются.
        text = text.replace("**", " ");
        // Двойное подчёркивание — markdown, но и разделитель server__tool.
        // Снимаем только те __, которые стоят на границе слова.
        text = text.replaceAll("(?<!\\w)__|__(?!\\w)", " ");
        text = text.replaceAll("`([^`]*)`", "$1");
        text = text.replaceAll("\\s+", " ").strip();
        if (text.isBlank()) {
            text = original.replace("```", " ")
                    .replaceAll("\\s+", " ").strip();
        }
        return text.isBlank() ? original : text;
    }

    private ToolResult execute(ToolCall call, AgentSession session, String lastUserMessage,
                               PipelineTurn turn) {
        ToolBinding binding = tools.find(call.name()).orElse(null);
        if (binding == null) {
            return new ToolResult(call.id(), call.name(),
                    "Неизвестный инструмент: " + call.name(), true);
        }
        ToolContext context = new ToolContext(session.id(), clock, lastUserMessage);
        JsonNode arguments = call.arguments();
        if (turn != null && turn.handles(binding)) {
            PipelineTurn.Prepared prepared = turn.prepare(binding, arguments);
            if (prepared.blocked()) {
                return new ToolResult(call.id(), call.name(), prepared.reason(), true);
            }
            arguments = prepared.arguments();
        }
        ToolResult result = invoker.invoke(binding, arguments, context,
                session.limits().toolTimeout());
        if (turn != null && turn.handles(binding)) {
            turn.after(binding.name(), result);
        }
        return new ToolResult(call.id(), call.name(), result.content(), result.error());
    }

    private static List<AgentMessage> recentMessages(List<AgentMessage> messages, int windowSize) {
        int size = Math.max(1, windowSize);
        int start = Math.max(0, messages.size() - size);
        while (start > 0 && messages.get(start).role() != Role.USER) {
            start--;
        }
        return messages.subList(start, messages.size());
    }

    private AgentSession updated(AgentSession session, List<AgentMessage> messages) {
        return new AgentSession(
                session.id(), session.title(), session.mode(), session.modelId(),
                session.strategy(), messages, session.facts(), session.summary(),
                session.summaryThrough(), session.limits(), session.createdAt(), Instant.now(clock));
    }

    private static Usage add(Usage a, Usage b) {
        if (b == null) {
            return a;
        }
        return new Usage(
                nullableSum(a.promptTokens(), b.promptTokens()),
                nullableSum(a.completionTokens(), b.completionTokens()),
                nullableSum(a.cachedTokens(), b.cachedTokens()),
                (a.durationMs() == null ? 0 : a.durationMs())
                        + (b.durationMs() == null ? 0 : b.durationMs()));
    }

    private static Integer nullableSum(Integer a, Integer b) {
        if (a == null || b == null) {
            return null;
        }
        return a + b;
    }

    /** Код отказа модели для SSE-события {@code agent_error}; иначе {@code null}. */
    private static String failureCode(RuntimeException e) {
        return e instanceof ModelException model && model.code() != null
                ? model.code().name() : null;
    }

}
