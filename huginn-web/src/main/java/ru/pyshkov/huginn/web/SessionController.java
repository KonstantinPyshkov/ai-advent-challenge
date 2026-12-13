package ru.pyshkov.huginn.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.runtime.InvariantService;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentSettings;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.MemoryStore;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.SessionSummary;
import ru.pyshkov.huginn.core.TaskStore;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class SessionController {

    private static final DateTimeFormatter SESSION_TITLE =
            DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm");

    /** Стратегия режима диалога Дня 25. */
    private static final String DIALOGUE_STRATEGY = "dialogue";

    private final ConversationStore store;
    private final AgentSettings settings;
    private final ModelPort model;
    private final TaskStore tasks;
    private final MemoryStore memory;
    private final InvariantService invariants;

    public SessionController(ConversationStore store, AgentSettings settings, ModelPort model,
                             TaskStore tasks, MemoryStore memory,
                             InvariantService invariants) {
        this.store = store;
        this.settings = settings;
        this.model = model;
        this.tasks = tasks;
        this.memory = memory;
        this.invariants = invariants;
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
        String requestedTitle = request == null || request.title() == null
                ? "" : request.title().strip();
        String title = requestedTitle.isBlank() || "Новый чат".equals(requestedTitle)
                ? "Чат " + now.atZone(ZoneId.systemDefault()).format(SESSION_TITLE)
                : requestedTitle;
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
                0,
                new AgentLimits(
                        settings.maxSteps(),
                        settings.maxToolCalls(),
                        settings.toolTimeout(),
                        settings.requestTimeout(),
                        model.descriptor().contextLimit()),
                now,
                now
        );
        return created(session);
    }

    private AgentSession created(AgentSession session) {
        AgentSession saved = store.create(session);
        try {
            invariants.ensureSessionFile(saved.id());
        } catch (RuntimeException e) {
            // Политика не должна блокировать создание чата: без файла правило
            // просто не добавится, а ошибку видно в логе.
            System.err.println("Не удалось создать локальный файл инвариантов: "
                    + e.getMessage());
        }
        return saved;
    }

    @GetMapping("/sessions/{id}")
    public ResponseEntity<AgentSession> session(@PathVariable("id") String id) {
        return store.find(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PatchMapping("/sessions/{id}")
    public ResponseEntity<AgentSession> rename(@PathVariable("id") String id,
                                               @RequestBody RenameSessionRequest request) {
        if (request == null) {
            return ResponseEntity.badRequest().build();
        }
        String strategy = request.strategy() == null
                ? null : request.strategy().strip().toLowerCase();
        if (strategy != null && !strategy.equals("full") && !strategy.equals("summary")
                && !strategy.equals("sliding") && !strategy.equals("facts")
                && !strategy.equals("memory") && !strategy.equals(DIALOGUE_STRATEGY)) {
            return ResponseEntity.badRequest().build();
        }
        return store.find(id)
                .map(session -> {
                    // Режим диалога включается только в начале чата и после
                    // включения не выключается: иначе неполные вопросы остались
                    // бы без истории и памяти задачи.
                    if (DIALOGUE_STRATEGY.equals(strategy) && !session.messages().isEmpty()) {
                        return ResponseEntity.badRequest().body(session);
                    }
                    if (DIALOGUE_STRATEGY.equals(session.strategy())
                            && strategy != null && !DIALOGUE_STRATEGY.equals(strategy)) {
                        return ResponseEntity.badRequest().body(session);
                    }
                    String title = request.title() == null || request.title().isBlank()
                            ? session.title() : request.title().strip();
                    if (title.length() > 80) {
                        return ResponseEntity.badRequest().body(session);
                    }
                    java.time.Instant now = java.time.Instant.now();
                    AgentSession updated = new AgentSession(
                            session.id(), title, session.mode(), session.modelId(),
                            strategy == null ? session.strategy() : strategy,
                            session.messages(), session.facts(),
                            session.summary(), session.summaryThrough(),
                            session.limits(), session.createdAt(), now);
                    store.save(updated);
                    return ResponseEntity.ok(updated);
                })
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).build());
    }

    @PostMapping("/sessions/{id}/branches")
    public ResponseEntity<AgentSession> branch(@PathVariable("id") String id,
                                               @RequestBody(required = false) BranchRequest request) {
        return store.find(id).map(source -> {
            int checkpoint = source.messages().size() - 1;
            if (request != null && request.messageId() != null && !request.messageId().isBlank()) {
                checkpoint = -1;
                for (int i = 0; i < source.messages().size(); i++) {
                    if (source.messages().get(i).id().equals(request.messageId())) {
                        checkpoint = i;
                        break;
                    }
                }
            }
            if (checkpoint < 0) {
                return ResponseEntity.badRequest().<AgentSession>build();
            }
            java.time.Instant now = java.time.Instant.now();
            String title = request == null || request.title() == null || request.title().isBlank()
                    ? "Ветка · " + source.title()
                    : request.title().strip();
            java.util.List<ru.pyshkov.huginn.core.AgentMessage> copied = new java.util.ArrayList<>();
            for (ru.pyshkov.huginn.core.AgentMessage message
                    : source.messages().subList(0, checkpoint + 1)) {
                copied.add(new ru.pyshkov.huginn.core.AgentMessage(
                        UUID.randomUUID().toString(), message.role(), message.content(),
                        message.toolCalls(), message.toolCallId(), message.toolName(),
                        message.usage(), message.createdAt(), message.status()));
            }
            AgentSession child = new AgentSession(
                    UUID.randomUUID().toString(), title, source.mode(), source.modelId(),
                    source.strategy(), copied, source.facts(), source.summary(),
                    Math.min(source.summaryThrough(), checkpoint + 1),
                    source.limits(), now, now);
            return ResponseEntity.ok(created(child));
        }).orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).build());
    }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") String id) {
        // Удаляем всё, что привязано к чату: состояние задачи и рабочую память.
        tasks.delete(id);
        memory.clear(MemoryLayer.WORKING, id);
        store.delete(id);
        invariants.onSessionDeleted(id);
        return ResponseEntity.noContent().build();
    }

    public record CreateSessionRequest(String title, Mode mode, String modelId) {
    }

    public record RenameSessionRequest(String title, String strategy) {
    }

    public record BranchRequest(String messageId, String title) {
    }
}
