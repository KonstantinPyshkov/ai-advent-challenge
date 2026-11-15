package ru.pyshkov.huginn.web;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.SessionSummary;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class SessionController {

    private final ConversationStore store;

    public SessionController(ConversationStore store) {
        this.store = store;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "ok", "name", "Huginn");
    }

    @GetMapping("/sessions")
    public List<SessionSummary> sessions() {
        return store.list();
    }

    @PostMapping("/sessions")
    public AgentSession create(@RequestBody(required = false) CreateSessionRequest request) {
        Instant now = Instant.now();
        String title = request == null || request.title() == null || request.title().isBlank()
                ? "Новый чат"
                : request.title().strip();
        String modelId = request == null || request.modelId() == null || request.modelId().isBlank()
                ? "qwen3.5:9b-mlx"
                : request.modelId().strip();
        Mode mode = request == null || request.mode() == null ? Mode.LOCAL : request.mode();
        AgentSession session = new AgentSession(
                UUID.randomUUID().toString(),
                title,
                mode,
                modelId,
                "full",
                List.of(),
                Map.of(),
                null,
                AgentLimits.defaults(),
                now,
                now
        );
        return store.create(session);
    }

    @GetMapping("/sessions/{id}")
    public ResponseEntity<AgentSession> session(@PathVariable("id") String id) {
        return store.find(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") String id) {
        store.delete(id);
        return ResponseEntity.noContent().build();
    }

    public record CreateSessionRequest(String title, Mode mode, String modelId) {
    }
}
