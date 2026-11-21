package ru.pyshkov.huginn.web;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.AgentSettings;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.MemoryRecord;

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
        AgentSession session = sessions.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Сессия не найдена"));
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
        result.put("working", working);
        result.put("workingTokens", tokens(working));
        result.put("longTerm", longTerm);
        result.put("longTermTokens", tokens(longTerm));
        return result;
    }

    @PostMapping
    public MemoryRecord put(@RequestBody PutMemory request) {
        if (request.key() == null || request.key().isBlank()
                || request.value() == null || request.value().isBlank()) {
            throw new IllegalArgumentException("key и value обязательны");
        }
        MemoryLayer layer = request.layer() == null
                ? MemoryLayer.LONG_TERM
                : MemoryLayer.valueOf(request.layer().toUpperCase());
        if (layer == MemoryLayer.SHORT_TERM) {
            throw new IllegalArgumentException("SHORT_TERM хранится в messages и не принимается через API");
        }
        String scope = layer == MemoryLayer.WORKING
                ? request.sessionId() : MemoryService.USER_SCOPE;
        if (scope == null || scope.isBlank()) {
            throw new IllegalArgumentException("sessionId обязателен для working");
        }
        return memory.put(layer, scope, request.key().strip(), request.value().strip(),
                request.source() == null ? "manual" : request.source());
    }

    @DeleteMapping("/{layer}")
    public void clear(@PathVariable String layer, @RequestParam String sessionId) {
        MemoryLayer value = MemoryLayer.valueOf(layer.toUpperCase());
        if (value == MemoryLayer.SHORT_TERM) {
            AgentSession session = sessions.find(sessionId)
                    .orElseThrow(() -> new IllegalArgumentException("Сессия не найдена"));
            sessions.save(new AgentSession(
                    session.id(), session.title(), session.mode(), session.modelId(),
                    session.strategy(), List.of(), session.facts(), null, 0,
                    session.limits(), session.createdAt(), session.updatedAt()));
            return;
        }
        if (value == MemoryLayer.LONG_TERM) {
            // facts are the source of long-term memory; clear them too so the next
            // turn cannot re-migrate the values that were just removed.
            for (var summary : sessions.list()) {
                sessions.find(summary.id()).ifPresent(s -> sessions.save(new AgentSession(
                        s.id(), s.title(), s.mode(), s.modelId(), s.strategy(),
                        s.messages(), java.util.Map.of(), null, 0,
                        s.limits(), s.createdAt(), s.updatedAt())));
            }
        }
        memory.clear(value, value == MemoryLayer.WORKING
                ? sessionId : MemoryService.USER_SCOPE);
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

    public record PutMemory(String layer, String sessionId, String key, String value,
                            String source) {
    }
}
