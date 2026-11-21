package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.agent.tool.ToolRegistry;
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
            не вызывай. После получения результата инструмента сформулируй
            ответ.
            """;

    private static final String SHORT_ANSWER_CLAUSE = """
            Отвечай кратко: 1–3 предложения, без вступлений, без пересказа
            состояния задачи и без длинных списков, если пользователь не
            попросил подробнее.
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

    private final ModelPort model;
    private final ToolRegistry tools;
    private final Clock clock;
    private final String systemPrompt;
    private final AgentSettings settings;
    private final MemoryService memory;
    private final ProfileService profile;
    private final TaskService tasks;

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools) {
        this(model, tools, Clock.systemDefaultZone(), DEFAULT_SYSTEM_PROMPT,
                AgentSettings.defaults());
    }

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools, Clock clock) {
        this(model, tools, clock, DEFAULT_SYSTEM_PROMPT, AgentSettings.defaults());
    }

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools, AgentSettings settings) {
        this(model, tools, Clock.systemDefaultZone(), DEFAULT_SYSTEM_PROMPT, settings, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools, AgentSettings settings,
                               MemoryService memory) {
        this(model, tools, Clock.systemDefaultZone(), DEFAULT_SYSTEM_PROMPT, settings, memory);
    }

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools, AgentSettings settings,
                               MemoryService memory, ProfileService profile) {
        this(model, tools, Clock.systemDefaultZone(), DEFAULT_SYSTEM_PROMPT, settings,
                memory, profile, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools, AgentSettings settings,
                               MemoryService memory, ProfileService profile, TaskService tasks) {
        this(model, tools, Clock.systemDefaultZone(), DEFAULT_SYSTEM_PROMPT, settings,
                memory, profile, tasks);
    }

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools, Clock clock,
                               String systemPrompt) {
        this(model, tools, clock, systemPrompt, AgentSettings.defaults());
    }

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools, Clock clock,
                               String systemPrompt, AgentSettings settings) {
        this(model, tools, clock, systemPrompt, settings, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools, Clock clock,
                               String systemPrompt, AgentSettings settings,
                               MemoryService memory) {
        this(model, tools, clock, systemPrompt, settings, memory, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools, Clock clock,
                               String systemPrompt, AgentSettings settings,
                               MemoryService memory, ProfileService profile) {
        this(model, tools, clock, systemPrompt, settings, memory, profile, null);
    }

    public DefaultAgentRuntime(ModelPort model, ToolRegistry tools, Clock clock,
                               String systemPrompt, AgentSettings settings,
                               MemoryService memory, ProfileService profile,
                               TaskService tasks) {
        this.model = model;
        this.tools = tools;
        this.clock = clock;
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt.strip();
        this.settings = settings == null ? AgentSettings.defaults() : settings;
        this.memory = memory;
        this.profile = profile;
        this.tasks = tasks;
    }

    @Override
    public AgentTurnResult run(AgentSession session, String userMessage, Consumer<AgentEvent> events) {
        events.accept(new AgentEvent.TurnStarted(session.id()));
        List<AgentMessage> messages = new ArrayList<>(session.messages());
        messages.add(new AgentMessage(
                UUID.randomUUID().toString(), Role.USER, userMessage, List.of(), null,
                null, null, Instant.now(clock)));

        int toolCalls = 0;
        Usage total = new Usage(0, 0, null, 0L);

        for (int step = 0; step < session.limits().maxSteps(); step++) {
            List<AgentMessage> context = new ArrayList<>();
            if (!systemPrompt.isBlank()) {
                context.add(new AgentMessage(
                        "system", Role.SYSTEM, systemPrompt, List.of(), null, null,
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
                case "memory" -> {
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

            int limit = model.descriptor().contextLimit() == null
                    ? 0 : model.descriptor().contextLimit();
            int estimated = TokenEstimator.estimate(context) + settings.maxOutputTokens();
            if (limit > 0 && estimated > limit) {
                events.accept(new AgentEvent.ContextWarning(estimated, limit));
            }

            ChatCommand command = new ChatCommand(
                    context, tools.specs(), settings.temperature(), settings.maxOutputTokens(), false, List.of(), "chat");
            ChatResult result;
            try {
                result = model.chat(command, events);
            } catch (RuntimeException e) {
                events.accept(new AgentEvent.AgentError(e.getMessage()));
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
                events.accept(new AgentEvent.TurnFinished(assistant.content()));
                AgentSession updated = updated(session, messages);
                return new AgentTurnResult(updated, assistant.content(), total);
            }

            for (ToolCall call : result.toolCalls()) {
                if (++toolCalls > session.limits().maxToolCalls()) {
                    events.accept(new AgentEvent.AgentError("Превышен лимит вызовов инструментов"));
                    throw new IllegalStateException("Превышен лимит вызовов инструментов");
                }
                events.accept(new AgentEvent.ToolCallRequested(call));
                ToolResult toolResult = execute(call, session.id(), userMessage);
                events.accept(new AgentEvent.ToolResultReady(toolResult));
                messages.add(new AgentMessage(
                        UUID.randomUUID().toString(), Role.TOOL,
                        toolResult.content(), List.of(), toolResult.toolCallId(),
                        toolResult.toolName(), null, Instant.now(clock)));
            }
        }

        events.accept(new AgentEvent.AgentError("Превышен лимит шагов агента"));
        throw new IllegalStateException("Превышен лимит шагов агента");
    }

    private ToolResult execute(ToolCall call, String sessionId, String lastUserMessage) {
        ToolPort tool = tools.find(call.name()).orElse(null);
        if (tool == null) {
            return new ToolResult(call.id(), call.name(),
                    "Неизвестный инструмент: " + call.name(), true);
        }
        try {
            ToolResult result = tool.execute(call.arguments(),
                    new ToolContext(sessionId, clock, lastUserMessage));
            return new ToolResult(call.id(), call.name(), result.content(), result.error());
        } catch (RuntimeException e) {
            return new ToolResult(call.id(), call.name(),
                    "Ошибка инструмента: " + e.getMessage(), true);
        }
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
}
