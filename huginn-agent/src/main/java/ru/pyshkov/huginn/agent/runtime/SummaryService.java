package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.ToolCall;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Creates and stores a rolling summary of older, already completed messages. */
public final class SummaryService {

    private static final String SUMMARY_INSTRUCTION = """
            Ты сжимаешь историю диалога для последующего продолжения работы.
            Сохрани конкретные детали:
            - имена и роли;
            - сроки и даты;
            - бюджеты и суммы;
            - ограничения;
            - принятые решения;
            - важные результаты инструментов.
            Не добавляй выводы, которых не было в истории.
            Верни краткий структурированный текст без вступлений.
            """;

    private final ModelPort model;
    private final int keepRecent;
    private final int summarizeEvery;
    private final int afterUserMessages;

    public SummaryService(ModelPort model, int keepRecent, int summarizeEvery) {
        this(model, keepRecent, summarizeEvery, 15);
    }

    public SummaryService(ModelPort model, int keepRecent, int summarizeEvery,
                          int afterUserMessages) {
        this.model = model;
        this.keepRecent = Math.max(1, keepRecent);
        this.summarizeEvery = Math.max(1, summarizeEvery);
        this.afterUserMessages = Math.max(1, afterUserMessages);
    }

    public AgentSession update(AgentSession session, Consumer<AgentEvent> events) {
        if (!"summary".equals(session.strategy()) || session.messages().size() <= keepRecent) {
            return session;
        }
        long userMessages = session.messages().stream()
                .filter(m -> m.role() == Role.USER)
                .count();
        if (userMessages < afterUserMessages) {
            return session;
        }

        int cutoff = safeCutoff(session);
        if (cutoff <= session.summaryThrough()) {
            return session;
        }
        int pending = cutoff - session.summaryThrough();
        if (pending < summarizeEvery) {
            return session;
        }

        try {
            List<AgentMessage> messages = session.messages()
                    .subList(session.summaryThrough(), cutoff);
            String prompt = prompt(session.summary(), messages);
            ChatCommand command = new ChatCommand(
                    List.of(
                            new AgentMessage("summary-system", Role.SYSTEM,
                                    SUMMARY_INSTRUCTION, List.of(), null, null, null,
                                    Instant.now()),
                            new AgentMessage("summary-user", Role.USER,
                                    prompt, List.of(), null, null, null, Instant.now())
                    ),
                    List.of(), 0.0, 1200, false, List.of(), "summary"
            );
            ChatResult result = model.chat(command);
            if (result.usage() != null) {
                events.accept(new AgentEvent.AuxiliaryUsage("summary", result.usage()));
            }
            if (result.content() == null || result.content().isBlank()) {
                events.accept(new AgentEvent.SummaryWarning(
                        "Модель вернула пустое summary; использована полная история."));
                return session;
            }
            String summary = result.content().strip();
            int tokens = (int) Math.ceil(summary.length() / 3.0);
            events.accept(new AgentEvent.SummaryUpdated(
                    session.summaryThrough(), cutoff, tokens, summary));
            return new AgentSession(
                    session.id(), session.title(), session.mode(), session.modelId(),
                    session.strategy(), session.messages(), session.facts(), summary, cutoff,
                    session.limits(), session.createdAt(), Instant.now());
        } catch (RuntimeException e) {
            events.accept(new AgentEvent.SummaryWarning(
                    "Не удалось обновить summary: " + e.getMessage()));
            return session;
        }
    }

    private int safeCutoff(AgentSession session) {
        int desired = session.messages().size() - keepRecent;
        int cutoff = Math.max(session.summaryThrough(), desired);
        // Never split a user turn or an assistant/tool pair.
        while (cutoff > session.summaryThrough()
                && session.messages().get(cutoff).role() != Role.USER) {
            cutoff--;
        }
        return cutoff;
    }

    private String prompt(String previousSummary, List<AgentMessage> messages) {
        StringBuilder text = new StringBuilder();
        if (previousSummary != null && !previousSummary.isBlank()) {
            text.append("Предыдущее summary:\n").append(previousSummary).append("\n\n");
        }
        text.append("Новые сообщения:\n");
        for (AgentMessage message : messages) {
            text.append(message.role().name().toLowerCase()).append(": ")
                    .append(message.content() == null ? "" : message.content()).append('\n');
            for (ToolCall call : message.toolCalls()) {
                text.append("tool_call: ").append(call.name()).append(' ')
                        .append(call.arguments()).append('\n');
            }
        }
        return text.toString();
    }
}
