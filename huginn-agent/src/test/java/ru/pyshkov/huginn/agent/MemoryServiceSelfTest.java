package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.agent.store.SqliteMemoryStore;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.Mode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class MemoryServiceSelfTest {

    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("huginn-memory-", ".db");
        try {
            SqliteMemoryStore store = new SqliteMemoryStore(db.toString());
            MemoryService memory = new MemoryService(store);
            AgentSession session = new AgentSession(
                    "s1", "test", Mode.LOCAL, "fake", "memory",
                    List.of(), Map.of("бюджет", "300000"), null, 0,
                    AgentLimits.defaults(), Instant.now(), Instant.now());

            memory.migrateFacts(session);
            memory.put(MemoryLayer.WORKING, "s1", "цель", "пилот", "manual");

            require(store.list(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE).size() == 1,
                    "facts migration");
            require(store.list(MemoryLayer.WORKING, "s1").size() == 1,
                    "working record");
            require(memory.block(session).contains("пилот"), "context block");

            store.clear(MemoryLayer.WORKING, "s1");
            require(store.list(MemoryLayer.WORKING, "s1").isEmpty(), "working clear");
            require(store.list(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE).size() == 1,
                    "long-term kept");
            System.out.println("MemoryServiceSelfTest OK");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
