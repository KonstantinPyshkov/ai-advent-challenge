package ru.pyshkov.huginn.agent.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.MemoryAction;
import ru.pyshkov.huginn.core.MemoryChange;
import ru.pyshkov.huginn.core.MemoryKind;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.MemoryRecord;
import ru.pyshkov.huginn.core.MemoryStore;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Правила и разрешение конфликтов памяти. Единственное место, где факт
 * превращается в CREATE / REPLACE / APPEND / IGNORE_STALE и запись журнала.
 */
public final class MemoryService {

    public static final String USER_SCOPE = "user:default";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TASK_KEY = "задача";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final MemoryStore store;
    private final MemoryPolicy policy;
    private final Clock clock;

    public MemoryService(MemoryStore store) {
        this(store, MemoryPolicy.defaults(), Clock.systemDefaultZone());
    }

    public MemoryService(MemoryStore store, MemoryPolicy policy, Clock clock) {
        this.store = store;
        this.policy = policy == null ? MemoryPolicy.defaults() : policy;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public MemoryPolicy policy() {
        return policy;
    }

    public List<MemoryRecord> records(MemoryLayer layer, String scopeId) {
        return store.list(layer, scopeId);
    }

    public List<MemoryChange> changes(String sessionId, int limit) {
        return store.changes(sessionId, limit);
    }

    public Optional<MemoryChange> lastCleanup(String sessionId) {
        return store.lastCleanup(sessionId);
    }

    public void clear(MemoryLayer layer, String scopeId) {
        store.clear(layer, scopeId);
    }

    /**
     * Ручное добавление: явно выбранная рабочая память становится EPHEMERAL,
     * иначе тип берётся из политики.
     */
    public synchronized MemoryRecord putManual(String sessionId, String key, String value,
                                               String source, MemoryLayer requestedLayer,
                                               Instant recordedAt) {
        MemoryPolicy.Resolved resolved = policy.resolve(key);
        if (requestedLayer == MemoryLayer.WORKING
                && resolved.kind() != MemoryKind.EPHEMERAL) {
            throw new IllegalArgumentException("Ключ «" + resolved.key()
                    + "» не является рабочим по правилам памяти");
        }
        MemoryKind kind = requestedLayer == MemoryLayer.WORKING
                ? MemoryKind.EPHEMERAL : resolved.kind();
        MemoryLayer layer = layerOf(kind);
        String scope = scopeOf(kind, sessionId);
        MemoryLayer otherLayer = layer == MemoryLayer.WORKING
                ? MemoryLayer.LONG_TERM : MemoryLayer.WORKING;
        String otherScope = otherLayer == MemoryLayer.WORKING ? sessionId : USER_SCOPE;
        if (store.find(otherLayer, otherScope, resolved.key()).isPresent()) {
            throw new IllegalArgumentException("Ключ «" + resolved.key()
                    + "» уже есть в другом слое памяти: очистите его перед добавлением");
        }
        Instant at = recordedAt == null ? Instant.now(clock) : recordedAt;
        applyResolved(sessionId, resolved, kind, value, source == null ? "manual" : source,
                at, "ручное добавление", null);
        return store.find(layer, scope, resolved.key()).orElse(null);
    }

    /** Применяет факты, извлечённые из сообщения пользователя. */
    public synchronized List<MemoryChange> applyExtracted(String sessionId,
                                                          Map<String, List<String>> extracted,
                                                          Instant recordedAt,
                                                          Consumer<AgentEvent> events) {
        if (extracted == null || extracted.isEmpty()) {
            return List.of();
        }
        List<MemoryChange> changed = new ArrayList<>();
        Instant at = recordedAt == null ? Instant.now(clock) : recordedAt;
        for (Map.Entry<String, List<String>> entry : extracted.entrySet()) {
            List<String> values = entry.getValue();
            if (values == null || values.isEmpty()) {
                continue;
            }
            MemoryPolicy.Resolved resolved = policy.resolve(entry.getKey());
            if (resolved.kind() == MemoryKind.LIST) {
                for (String value : values) {
                    MemoryChange change = applyResolved(sessionId, resolved, resolved.kind(),
                            value, "facts", at, "извлечено из сообщения", events);
                    if (change != null) {
                        changed.add(change);
                    }
                }
            } else {
                String value = values.get(values.size() - 1);
                MemoryChange change = applyResolved(sessionId, resolved, resolved.kind(),
                        value, "facts", at, "извлечено из сообщения", events);
                if (change != null) {
                    changed.add(change);
                }
            }
        }
        return changed;
    }

    /** Системный working-факт при включении режима задачи. */
    public synchronized void taskStarted(String sessionId) {
        MemoryPolicy.Resolved resolved = new MemoryPolicy.Resolved(
                TASK_KEY, "Задача", MemoryKind.EPHEMERAL);
        applyResolved(sessionId, resolved, MemoryKind.EPHEMERAL, "в работе",
                "task", Instant.now(clock), "режим задачи включён", null);
    }

    /** Завершение задачи: очищает рабочую память, long-term не трогает. */
    public synchronized void taskCompleted(String sessionId) {
        int removed = store.clear(MemoryLayer.WORKING, sessionId);
        Instant now = Instant.now(clock);
        store.apply(null, new MemoryChange(0, MemoryLayer.WORKING, sessionId, sessionId,
                "рабочая память", MemoryKind.EPHEMERAL, MemoryAction.CLEAR_WORKING,
                String.valueOf(removed), null, "task", now, now, "задача завершена"));
    }

    /** Блок памяти для системного промпта. */
    public String block(AgentSession session) {
        return block(session == null ? null : session.id());
    }

    public String block(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return "";
        }
        List<MemoryRecord> working = store.list(MemoryLayer.WORKING, sessionId);
        List<MemoryRecord> longTerm = store.list(MemoryLayer.LONG_TERM, USER_SCOPE);
        Map<String, MemoryRecord> chosen = choose(working, longTerm);
        if (chosen.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        text.append("Актуальные значения памяти. Это источник истины: если в истории ")
                .append("диалога встречается другое значение того же факта, верно значение ")
                .append("отсюда.\n\n");
        append(text, "Рабочая память", chosen.values().stream()
                .filter(record -> record.layer() == MemoryLayer.WORKING).toList());
        append(text, "Долговременная память", chosen.values().stream()
                .filter(record -> record.layer() == MemoryLayer.LONG_TERM).toList());
        return text.toString();
    }

    /** Проверка блока памяти: текущие значения, заменённые значения и утечки. */
    public PromptPreview preview(String sessionId) {
        String block = block(sessionId);
        List<MemoryRecord> working = store.list(MemoryLayer.WORKING, sessionId);
        List<MemoryRecord> longTerm = store.list(MemoryLayer.LONG_TERM, USER_SCOPE);
        Map<String, MemoryRecord> chosen = choose(working, longTerm);
        Map<String, String> current = new LinkedHashMap<>();
        for (MemoryRecord record : chosen.values()) {
            current.put(record.key(), record.kind() == MemoryKind.LIST
                    ? String.join("; ", listValues(record.value()))
                    : record.value());
        }
        Map<String, List<String>> superseded = new LinkedHashMap<>();
        for (MemoryChange change : store.changes(sessionId, 500)) {
            if (change.action() == MemoryAction.REPLACE
                    && change.oldValue() != null && !change.oldValue().isBlank()) {
                superseded.computeIfAbsent(change.key(), key -> new ArrayList<>())
                        .add(change.oldValue());
            }
        }
        List<Leak> leaks = new ArrayList<>();
        String normalizedBlock = normalize(block);
        for (Map.Entry<String, List<String>> entry : superseded.entrySet()) {
            String currentValue = normalize(current.getOrDefault(entry.getKey(), ""));
            for (String oldValue : entry.getValue()) {
                String normalizedOld = normalize(oldValue);
                if (normalizedOld.length() < 4
                        || normalizedOld.matches("\\d+")
                        || currentValue.contains(normalizedOld)) {
                    continue;
                }
                if (normalizedBlock.contains(normalizedOld)) {
                    leaks.add(new Leak(entry.getKey(), oldValue));
                }
            }
        }
        List<String> duplicates = new ArrayList<>();
        for (MemoryRecord record : longTerm) {
            if (working.stream().anyMatch(item -> item.key().equals(record.key()))) {
                duplicates.add(record.key());
            }
        }
        return new PromptPreview(block, current, superseded, leaks, duplicates);
    }

    private static Map<String, MemoryRecord> choose(List<MemoryRecord> working,
                                                    List<MemoryRecord> longTerm) {
        Map<String, MemoryRecord> chosen = new LinkedHashMap<>();
        for (MemoryRecord record : working) {
            chosen.put(record.key(), record);
        }
        for (MemoryRecord record : longTerm) {
            chosen.merge(record.key(), record,
                    (left, right) -> right.recordedAt().isAfter(left.recordedAt())
                            ? right : left);
        }
        return chosen;
    }

    private MemoryChange applyResolved(String sessionId, MemoryPolicy.Resolved resolved,
                                       MemoryKind kind, String value, String source,
                                       Instant recordedAt, String reason,
                                       Consumer<AgentEvent> events) {
        String cleanValue = value == null ? "" : value.strip();
        if (cleanValue.isEmpty()) {
            return null;
        }
        MemoryLayer layer = layerOf(kind);
        String scope = scopeOf(kind, sessionId);
        Optional<MemoryRecord> existing = store.find(layer, scope, resolved.key());
        Instant now = Instant.now(clock);

        if (kind == MemoryKind.LIST) {
            return applyList(sessionId, resolved, layer, scope, existing, cleanValue,
                    source, recordedAt, now, reason, events);
        }

        MemoryAction action;
        String oldValue = existing.map(MemoryRecord::value).orElse(null);
        if (existing.isEmpty()) {
            action = MemoryAction.CREATE;
        } else if (cleanValue.equals(existing.get().value())) {
            return null;
        } else if (!recordedAt.isAfter(existing.get().recordedAt())) {
            action = MemoryAction.IGNORE_STALE;
        } else {
            action = MemoryAction.REPLACE;
        }

        MemoryRecord record = null;
        if (action != MemoryAction.IGNORE_STALE) {
            record = new MemoryRecord(
                    existing.map(MemoryRecord::id).orElseGet(() -> UUID.randomUUID().toString()),
                    layer, scope, resolved.key(), kind, cleanValue, source,
                    recordedAt, existing.map(MemoryRecord::createdAt).orElse(now), now);
        }
        MemoryChange change = new MemoryChange(0, layer, sessionId, scope, resolved.key(),
                kind, action, oldValue, cleanValue, source, recordedAt, now,
                action == MemoryAction.IGNORE_STALE
                        ? "более раннее или равное время записи" : reason);
        store.apply(record, change);
        emit(events, resolved.key(), action, oldValue, cleanValue);
        return change;
    }

    private MemoryChange applyList(String sessionId, MemoryPolicy.Resolved resolved,
                                   MemoryLayer layer, String scope,
                                   Optional<MemoryRecord> existing, String value,
                                   String source, Instant recordedAt, Instant now,
                                   String reason, Consumer<AgentEvent> events) {
        List<ListItem> items = existing.map(record -> items(record.value(),
                record.recordedAt())).orElseGet(ArrayList::new);
        String normalized = normalize(value);
        for (ListItem item : items) {
            if (normalize(item.v()).equals(normalized)) {
                return null;
            }
        }
        items.add(new ListItem(value, recordedAt.toString(), source));
        String json;
        try {
            json = JSON.writeValueAsString(items);
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось сериализовать список памяти", e);
        }
        MemoryRecord record = new MemoryRecord(
                existing.map(MemoryRecord::id).orElseGet(() -> UUID.randomUUID().toString()),
                layer, scope, resolved.key(), MemoryKind.LIST, json, source,
                recordedAt, existing.map(MemoryRecord::createdAt).orElse(now), now);
        MemoryChange change = new MemoryChange(0, layer, sessionId, scope, resolved.key(),
                MemoryKind.LIST, MemoryAction.APPEND, null, value, source,
                recordedAt, now, reason);
        store.apply(record, change);
        emit(events, resolved.key(), MemoryAction.APPEND, null, value);
        return change;
    }

    private static void append(StringBuilder text, String title, List<MemoryRecord> records) {
        if (records.isEmpty()) {
            return;
        }
        text.append(title).append(":\n");
        for (MemoryRecord record : records) {
            if (record.kind() == MemoryKind.LIST) {
                text.append("- ").append(record.key()).append(":\n");
                for (ListItem item : items(record.value(), record.recordedAt())) {
                    text.append("  - ").append(item.v()).append(" (")
                            .append(time(item.at())).append(")\n");
                }
            } else {
                text.append("- ").append(record.key()).append(": ")
                        .append(record.value()).append(" (")
                        .append(time(record.recordedAt())).append(")\n");
            }
        }
        text.append('\n');
    }

    public static List<ListItem> items(String value, Instant fallback) {
        List<ListItem> items = new ArrayList<>();
        if (value == null || value.isBlank()) {
            return items;
        }
        try {
            JsonNode root = JSON.readTree(value);
            if (root.isArray()) {
                for (JsonNode node : root) {
                    String text = node.path("v").asText("");
                    if (!text.isBlank()) {
                        items.add(new ListItem(text, node.path("at").asText(fallback.toString()),
                                node.path("source").asText("")));
                    }
                }
                return items;
            }
        } catch (Exception ignored) {
            // legacy-значение строкой
        }
        items.add(new ListItem(value, fallback.toString(), ""));
        return items;
    }

    private static List<String> listValues(String value) {
        return items(value, Instant.EPOCH).stream().map(ListItem::v).toList();
    }

    private static String time(String iso) {
        try {
            return time(Instant.parse(iso));
        } catch (Exception e) {
            return iso;
        }
    }

    private static String time(Instant instant) {
        return TIME.format(instant.atZone(ZoneId.systemDefault()));
    }

    private static MemoryLayer layerOf(MemoryKind kind) {
        return kind == MemoryKind.EPHEMERAL ? MemoryLayer.WORKING : MemoryLayer.LONG_TERM;
    }

    private static String scopeOf(MemoryKind kind, String sessionId) {
        return kind == MemoryKind.EPHEMERAL ? sessionId : USER_SCOPE;
    }

    private static void emit(Consumer<AgentEvent> events, String key, MemoryAction action,
                             String oldValue, String newValue) {
        if (events != null) {
            events.accept(new AgentEvent.MemoryChanged(key, action.name(), oldValue, newValue));
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT)
                .replace('ё', 'е').replaceAll("\\s+", " ");
    }

    public record ListItem(String v, String at, String source) {
    }

    public record Leak(String key, String value) {
    }

    public record PromptPreview(String block, Map<String, String> current,
                                Map<String, List<String>> superseded, List<Leak> leaks,
                                List<String> duplicates) {
    }
}
