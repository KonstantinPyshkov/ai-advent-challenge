package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.MemoryPolicy;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.agent.store.SqliteMemoryStore;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.MemoryAction;
import ru.pyshkov.huginn.core.MemoryChange;
import ru.pyshkov.huginn.core.MemoryKind;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.MemoryRecord;
import ru.pyshkov.huginn.core.Mode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MemoryConflictSelfTest {

    private static final Instant T1 = Instant.parse("2026-11-21T12:00:00Z");
    private static final Instant T2 = Instant.parse("2026-11-21T12:10:00Z");
    private static final Instant T3 = Instant.parse("2026-11-21T12:20:00Z");

    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("huginn-memory-conflict-", ".db");
        try {
            SqliteMemoryStore store = new SqliteMemoryStore(db.toString());
            Clock clock = Clock.fixed(T3, ZoneOffset.UTC);
            MemoryService memory = new MemoryService(store, MemoryPolicy.defaults(), clock);
            AgentSession session = new AgentSession(
                    "s1", "test", Mode.LOCAL, "fake", "memory",
                    List.of(), Map.of(), null, 0, AgentLimits.defaults(), T1, T1);

            memory.applyExtracted("s1", facts("срок", "20 ноября"), T1, null);
            require(find(store, "срок").kind() == MemoryKind.SINGLE, "single kind");
            require(find(store, "срок").value().equals("20 ноября"), "create");

            memory.applyExtracted("s1", facts("срок", "15 декабря"), T2, null);
            require(find(store, "срок").value().equals("15 декабря"), "replace");
            MemoryChange replace = last(memory, "срок");
            require(replace.action() == MemoryAction.REPLACE, "replace action");
            require("20 ноября".equals(replace.oldValue()), "old value");
            require("15 декабря".equals(replace.newValue()), "new value");

            memory.applyExtracted("s1", facts("срок", "1 декабря"),
                    Instant.parse("2026-11-21T11:00:00Z"), null);
            require(find(store, "срок").value().equals("15 декабря"), "stale kept");
            require(last(memory, "срок").action() == MemoryAction.IGNORE_STALE,
                    "stale logged");

            memory.applyExtracted("s1", facts("срок", "16 декабря"), T2, null);
            require(find(store, "срок").value().equals("15 декабря"), "equal time rejected");
            require(last(memory, "срок").action() == MemoryAction.IGNORE_STALE,
                    "equal time logged");

            int before = memory.changes("s1", 100).size();
            memory.applyExtracted("s1", facts("срок", "15 декабря"), T3, null);
            require(memory.changes("s1", 100).size() == before, "same value is no-op");

            memory.applyExtracted("s1", facts("принятые решения", "SQLite"), T1, null);
            memory.applyExtracted("s1", facts("принятые решения", "пилот"), T2, null);
            memory.applyExtracted("s1", facts("принятые решения", "SQLite"), T3, null);
            MemoryRecord list = find(store, "принятые решения");
            require(list.kind() == MemoryKind.LIST, "list kind");
            require(MemoryService.items(list.value(), list.recordedAt()).size() == 2,
                    "list dedupe");
            require(list.value().contains("SQLite") && list.value().contains("пилот"),
                    "list values");

            String block = memory.block(session);
            require(block.contains("15 декабря"), "block current value");
            require(!block.contains("20 ноября"), "block has no stale value");
            require(block.contains("SQLite"), "block list");

            memory.applyExtracted("s1", facts("требование", "тёмная тема"),
                    Instant.parse("2026-11-21T12:30:00Z"), null);
            memory.applyExtracted("s1", facts("требование", "тёмная тема отменена"),
                    Instant.parse("2026-11-21T12:40:00Z"), null);
            require(find(store, "требование").value().contains("отменена"),
                    "cancel as replace");
            MemoryService.PromptPreview preview = memory.preview("s1");
            require(preview.leaks().isEmpty(), "no leaks: " + preview.leaks());

            memory.putManual("s1", "версия", "v1", "manual", MemoryLayer.LONG_TERM, null);
            boolean rejected = false;
            try {
                memory.putManual("s1", "версия", "v2", "manual", MemoryLayer.WORKING, null);
            } catch (IllegalArgumentException e) {
                rejected = true;
            }
            require(rejected, "cross-layer duplicate must be rejected");

            boolean policyRejected = false;
            try {
                memory.putManual("s1", "статус", "x", "manual",
                        MemoryLayer.WORKING, null);
            } catch (IllegalArgumentException e) {
                policyRejected = true;
            }
            require(policyRejected, "non-ephemeral key cannot be manual working");

            Instant duplicateAt = Instant.parse("2026-11-21T13:00:00Z");
            store.apply(new MemoryRecord("dup-version", MemoryLayer.WORKING, "s1", "версия",
                            MemoryKind.SINGLE, "v2", "manual", duplicateAt,
                            duplicateAt, duplicateAt),
                    new MemoryChange(0, MemoryLayer.WORKING, "s1", "s1", "версия",
                            MemoryKind.SINGLE, MemoryAction.CREATE, null, "v2", "manual",
                            duplicateAt, duplicateAt, "тест дубля"));
            MemoryService.PromptPreview deduped = memory.preview("s1");
            require(deduped.duplicates().contains("версия"), "duplicate detected");
            require(deduped.block().contains("v2"), "newer layer wins");
            require(!deduped.block().contains("v1"), "older layer hidden");

            memory.applyExtracted("s1", facts("рабочая заметка", "проверить бюджет"), T3, null);
            require(store.find(MemoryLayer.WORKING, "s1", "рабочая заметка").isPresent(),
                    "ephemeral in working");
            require(store.find(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE,
                    "рабочая заметка").isEmpty(), "ephemeral not long-term");

            memory.applyExtracted("s1", facts("задача", "сделать X"), T1, null);
            require(store.find(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE, "задача")
                    .isEmpty(), "задача is not a long-term key");
            require(find(store, "цель").value().equals("сделать X"),
                    "задача maps to цель");

            memory.taskStarted("s1");
            require(store.find(MemoryLayer.WORKING, "s1", "задача").isPresent(),
                    "task working fact");
            require(memory.block(session).contains("- цель: сделать X"),
                    "user goal in long-term");
            memory.taskCompleted("s1");
            require(store.list(MemoryLayer.WORKING, "s1").isEmpty(), "working cleared");
            require(find(store, "срок") != null, "long-term kept");
            require(memory.changes("s1", 100).stream()
                            .anyMatch(c -> c.action() == MemoryAction.CLEAR_WORKING),
                    "cleanup logged");
            require(memory.lastCleanup("s1").isPresent(), "last cleanup available");

            System.out.println("MemoryConflictSelfTest OK");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static Map<String, List<String>> facts(String key, String value) {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put(key, List.of(value));
        return map;
    }

    private static MemoryRecord find(SqliteMemoryStore store, String key) {
        return store.find(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE, key)
                .orElseThrow(() -> new AssertionError("missing fact: " + key));
    }

    private static MemoryChange last(MemoryService memory, String key) {
        return memory.changes("s1", 100).stream()
                .filter(change -> change.key().equals(key))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no change for " + key));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
