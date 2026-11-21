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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Extracts durable key-value facts from each user message. */
public final class FactsService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern MEMORY_QUESTION = Pattern.compile(
            "(?iu)(что\\s+(сейчас\\s+)?записано|назови\\s+(текущее\\s+)?значени"
            + "|скопируй|текущее\\s+значение\\s+факта|проверь\\s+память"
            + "|покажи\\s+память)");

    private final ModelPort model;
    private final MemoryPolicy policy;

    public FactsService(ModelPort model) {
        this(model, MemoryPolicy.defaults());
    }

    public FactsService(ModelPort model, MemoryPolicy policy) {
        this.model = model;
        this.policy = policy == null ? MemoryPolicy.defaults() : policy;
    }

    public FactsUpdate update(AgentSession session, String userMessage,
                              Consumer<AgentEvent> events) {
        Instant recordedAt = Instant.now();
        if ((!"facts".equals(session.strategy()) && !"memory".equals(session.strategy()))
                || userMessage == null || userMessage.isBlank()
                || MEMORY_QUESTION.matcher(userMessage).find()) {
            return new FactsUpdate(session, Map.of(), recordedAt);
        }
        try {
            String prompt = policy.promptBlock()
                    + "\nНовое сообщение пользователя:\n" + userMessage;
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
                return new FactsUpdate(session, Map.of(), recordedAt);
            }
            Map<String, List<String>> extracted = parse(result.content());
            if (extracted.isEmpty()) {
                return new FactsUpdate(session, Map.of(), recordedAt);
            }
            if ("facts".equals(session.strategy())) {
                return new FactsUpdate(merge(session, extracted, events), extracted, recordedAt);
            }
            return new FactsUpdate(session, extracted, recordedAt);
        } catch (RuntimeException | java.io.IOException e) {
            events.accept(new AgentEvent.FactsWarning(
                    "Не удалось обновить facts: " + e.getMessage()));
            return new FactsUpdate(session, Map.of(), recordedAt);
        }
    }

    private static AgentSession merge(AgentSession session,
                                      Map<String, List<String>> extracted,
                                      Consumer<AgentEvent> events) {
        Map<String, String> merged = new LinkedHashMap<>(session.facts());
        extracted.forEach((key, values) ->
                merged.put(key.strip(), String.join("; ", values)));
        if (merged.equals(session.facts())) {
            return session;
        }
        events.accept(new AgentEvent.FactsUpdated(merged.size(), merged));
        return new AgentSession(
                session.id(), session.title(), session.mode(), session.modelId(),
                session.strategy(), session.messages(), merged, session.summary(),
                session.summaryThrough(), session.limits(),
                session.createdAt(), Instant.now());
    }

    private static Map<String, List<String>> parse(String content) throws java.io.IOException {
        String raw = stripFence(content);
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start >= 0 && end > start) {
            raw = raw.substring(start, end + 1);
        }
        JsonNode root = JSON.readTree(raw);
        Map<String, List<String>> extracted = new LinkedHashMap<>();
        if (!root.isObject()) {
            return extracted;
        }
        root.fields().forEachRemaining(entry -> {
            List<String> values = new ArrayList<>();
            JsonNode value = entry.getValue();
            if (value.isArray()) {
                for (JsonNode item : value) {
                    if (item.isValueNode() && !item.asText().isBlank()) {
                        values.add(item.asText().strip());
                    }
                }
            } else if (value.isValueNode() && !value.asText().isBlank()) {
                values.add(value.asText().strip());
            }
            if (!values.isEmpty()) {
                extracted.put(entry.getKey().strip(), values);
            }
        });
        return extracted;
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

    private static final String INSTRUCTION = """
            Ты извлекаешь устойчивые факты из сообщения пользователя.
            Верни ТОЛЬКО JSON-объект: ключ -> строка или массив строк.
            Используй известные ключи, если факт подходит; иначе придумай
            короткий новый ключ.
            Сохраняй: цель, сроки, бюджет, ограничения, предпочтения,
            принятые решения и договорённости.
            Правила:
            - возвращай только новые или изменившиеся факты;
            - для ключей типа «список» верни массив новых элементов;
            - если требование отменили, верни тот же ключ со значением
              «<предмет>: отменено», не удаляй ключ;
            - «подход» — выбранный способ, «принятые решения» — договорённости;
            - смену подхода не дублируй в «принятые решения»;
            - не добавляй факты, которых нет в сообщении;
            - если новых фактов нет, верни {}.
            Верни только JSON, без пояснений и без markdown.
            """;

    public record FactsUpdate(AgentSession session, Map<String, List<String>> extracted,
                              Instant recordedAt) {
    }
}
