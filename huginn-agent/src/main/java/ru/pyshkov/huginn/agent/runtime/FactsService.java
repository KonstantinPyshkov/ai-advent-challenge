package ru.pyshkov.huginn.agent.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Extracts durable key-value facts from each user message. */
public final class FactsService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INSTRUCTION = """
            Ты извлекаешь устойчивые факты из сообщения пользователя.
            Верни ТОЛЬКО JSON-объект с ключами и строковыми значениями.
            Сохраняй: цель, сроки, бюджет, ограничения, предпочтения,
            принятые решения и договорённости.
            Не добавляй факты, которых нет в сообщении.
            Если новых фактов нет, верни {}.

            Пример:
            Сообщение: "Проект Huginn, бюджет 300000 рублей, дедлайн 20 ноября."
            Ответ: {"проект":"Huginn","бюджет":"300000 рублей","дедлайн":"20 ноября"}

            Верни только JSON, без пояснений и без markdown.
            """;

    private final ModelPort model;

    public FactsService(ModelPort model) {
        this.model = model;
    }

    public AgentSession update(AgentSession session, String userMessage,
                               Consumer<AgentEvent> events) {
        if ((!"facts".equals(session.strategy()) && !"memory".equals(session.strategy()))
                || userMessage == null || userMessage.isBlank()) {
            return session;
        }
        try {
            String prompt = "Известные факты:\\n" + format(session.facts())
                    + "\\nНовое сообщение пользователя:\\n" + userMessage;
            ChatCommand command = new ChatCommand(
                    List.of(
                            new AgentMessage("facts-system", Role.SYSTEM, INSTRUCTION,
                                    List.of(), null, null, null, Instant.now()),
                            new AgentMessage("facts-user", Role.USER, prompt,
                                    List.of(), null, null, null, Instant.now())
                    ),
                    List.of(), 0.0, 500, false, List.of(), "facts"
            );
            ChatResult result = model.chat(command);
            if (result.usage() != null) {
                events.accept(new AgentEvent.AuxiliaryUsage("facts", result.usage()));
            }
            if (result.content() == null || result.content().isBlank()) {
                return session;
            }
            String raw = stripFence(result.content());
            int start = raw.indexOf('{');
            int end = raw.lastIndexOf('}');
            if (start >= 0 && end > start) {
                raw = raw.substring(start, end + 1);
            }
            JsonNode root = JSON.readTree(raw);
            if (!root.isObject()) {
                events.accept(new AgentEvent.FactsWarning(
                        "Модель вернула facts не в формате JSON."));
                return session;
            }
            Map<String, String> merged = new LinkedHashMap<>(session.facts());
            root.fields().forEachRemaining(entry -> {
                if (entry.getValue().isValueNode()) {
                    merged.put(entry.getKey(), entry.getValue().asText());
                }
            });
            if (merged.equals(session.facts())) {
                return session;
            }
            events.accept(new AgentEvent.FactsUpdated(merged.size(), merged));
            return new AgentSession(
                    session.id(), session.title(), session.mode(), session.modelId(),
                    session.strategy(), session.messages(), merged, session.summary(),
                    session.summaryThrough(), session.limits(),
                    session.createdAt(), Instant.now());
        } catch (RuntimeException | java.io.IOException e) {
            events.accept(new AgentEvent.FactsWarning(
                    "Не удалось обновить facts: " + e.getMessage()));
            return session;
        }
    }

    private static String format(Map<String, String> facts) {
        if (facts.isEmpty()) {
            return "(пусто)";
        }
        StringBuilder text = new StringBuilder();
        facts.forEach((key, value) -> text.append("- ").append(key)
                .append(": ").append(value).append('\n'));
        return text.toString();
    }

    private static String stripFence(String text) {
        String value = text.strip();
        if (value.startsWith("```")) {
            int first = value.indexOf('\n');
            int last = value.lastIndexOf("```");
            if (first >= 0 && last > first) {
                return value.substring(first + 1, last).strip();
            }
        }
        return value;
    }
}
