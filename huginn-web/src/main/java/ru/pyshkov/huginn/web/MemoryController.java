package ru.pyshkov.huginn.web;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.AgentSettings;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.MemoryChange;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.MemoryRecord;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/memory")
public class MemoryController {

    private final ConversationStore sessions;
    private final MemoryService memory;
    private final AgentSettings settings;

    public MemoryController(ConversationStore sessions, MemoryService memory,
                            AgentSettings settings) {
        this.sessions = sessions;
        this.memory = memory;
        this.settings = settings;
    }

    @GetMapping
    public Map<String, Object> get(@RequestParam String sessionId) {
        AgentSession session = requireSession(sessionId);
        Map<String, Object> result = new LinkedHashMap<>();
        int shortCount = Math.min(settings.windowSize(), session.messages().size());
        String shortText = session.messages().stream()
                .skip(Math.max(0, session.messages().size() - shortCount))
                .map(m -> m.content() == null ? "" : m.content())
                .reduce("", String::concat);
        result.put("shortTerm", Map.of(
                "count", shortCount,
                "tokens", estimate(shortText)));
        List<MemoryRecord> working = memory.records(MemoryLayer.WORKING, sessionId);
        List<MemoryRecord> longTerm = memory.records(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE);
        result.put("working", views(working));
        result.put("workingTokens", tokens(working));
        result.put("longTerm", views(longTerm));
        result.put("longTermTokens", tokens(longTerm));
        result.put("policySource", memory.policy().source());
        result.put("policyVersion", memory.policy().version());
        result.put("rules", memory.policy().view());
        result.put("kinds", memory.policy().kindCounts());
        result.put("lastCleanup", memory.lastCleanup(sessionId)
                .map(MemoryController::changeView).orElse(null));
        return result;
    }

    @PostMapping
    public Map<String, Object> put(@RequestBody PutMemory request) {
        if (request.key() == null || request.key().isBlank()
                || request.value() == null || request.value().isBlank()) {
            throw new IllegalArgumentException("key и value обязательны");
        }
        String sessionId = requireSession(request.sessionId()).id();
        MemoryLayer layer = request.layer() == null || request.layer().isBlank()
                ? MemoryLayer.LONG_TERM
                : MemoryLayer.valueOf(request.layer().toUpperCase());
        if (layer == MemoryLayer.SHORT_TERM) {
            throw new IllegalArgumentException(
                    "SHORT_TERM хранится в messages и не принимается через API");
        }
        Instant recordedAt = parseInstant(request.recordedAt());
        MemoryRecord record = memory.putManual(sessionId, request.key(), request.value(),
                request.source() == null ? "manual" : request.source(), layer, recordedAt);
        return record == null ? Map.of() : view(record);
    }

    @GetMapping("/changes")
    public List<Map<String, Object>> changes(@RequestParam String sessionId,
                                             @RequestParam(defaultValue = "100") int limit) {
        requireSession(sessionId);
        return memory.changes(sessionId, limit).stream()
                .map(MemoryController::changeView).toList();
    }

    @GetMapping("/prompt")
    public Map<String, Object> prompt(@RequestParam String sessionId) {
        requireSession(sessionId);
        MemoryService.PromptPreview preview = memory.preview(sessionId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("block", preview.block());
        result.put("current", preview.current());
        result.put("superseded", preview.superseded());
        result.put("leaks", preview.leaks());
        result.put("duplicates", preview.duplicates());
        return result;
    }

    @DeleteMapping("/{layer}")
    public void clear(@PathVariable String layer, @RequestParam String sessionId) {
        MemoryLayer value = MemoryLayer.valueOf(layer.toUpperCase());
        if (value == MemoryLayer.SHORT_TERM) {
            AgentSession session = requireSession(sessionId);
            sessions.save(new AgentSession(
                    session.id(), session.title(), session.mode(), session.modelId(),
                    session.strategy(), List.of(), session.facts(), null, 0,
                    session.limits(), session.createdAt(), session.updatedAt()));
            return;
        }
        memory.clear(value, value == MemoryLayer.WORKING
                ? sessionId : MemoryService.USER_SCOPE);
    }

    private AgentSession requireSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId обязателен");
        }
        return sessions.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Сессия не найдена"));
    }

    private static List<Map<String, Object>> views(List<MemoryRecord> records) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (MemoryRecord record : records) {
            result.add(view(record));
        }
        return result;
    }

    private static Map<String, Object> view(MemoryRecord record) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", record.id());
        item.put("layer", record.layer().name());
        item.put("key", record.key());
        item.put("kind", record.kind().name());
        item.put("value", record.value());
        item.put("source", record.source());
        item.put("recordedAt", record.recordedAt());
        item.put("updatedAt", record.updatedAt());
        if (record.kind() == ru.pyshkov.huginn.core.MemoryKind.LIST) {
            item.put("items", MemoryService.items(record.value(), record.recordedAt()));
        }
        return item;
    }

    private static Map<String, Object> changeView(MemoryChange change) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", change.id());
        item.put("layer", change.layer().name());
        item.put("key", change.key());
        item.put("kind", change.kind().name());
        item.put("action", change.action().name());
        item.put("oldValue", change.oldValue());
        item.put("newValue", change.newValue());
        item.put("source", change.source());
        item.put("recordedAt", change.recordedAt());
        item.put("changedAt", change.changedAt());
        item.put("reason", change.reason());
        return item;
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (Exception e) {
            throw new IllegalArgumentException("recordedAt должен быть ISO-8601");
        }
    }

    private static int estimate(String text) {
        return (int) Math.ceil(text.length() / 3.0);
    }

    private static int tokens(List<MemoryRecord> records) {
        StringBuilder text = new StringBuilder();
        for (MemoryRecord record : records) {
            text.append(record.key()).append(' ').append(record.value()).append('\n');
        }
        return estimate(text.toString());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalid(IllegalArgumentException e) {
        return Map.of("error", e.getMessage());
    }

    public record PutMemory(String layer, String sessionId, String key, String value,
                            String source, String recordedAt) {
    }
}
