package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.FactsService;
import ru.pyshkov.huginn.agent.runtime.MemoryPolicy;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.agent.store.SqliteMemoryStore;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.MemoryKind;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Usage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public final class FactsMemorySelfTest {

    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("huginn-facts-memory-", ".db");
        try {
            SqliteMemoryStore store = new SqliteMemoryStore(db.toString());
            MemoryService memory = new MemoryService(store, MemoryPolicy.defaults(),
                    Clock.fixed(Instant.parse("2026-11-21T12:00:00Z"), ZoneOffset.UTC));
            FactsService facts = new FactsService(new FakeModel(), MemoryPolicy.defaults());
            AgentSession session = new AgentSession(
                    "s1", "test", Mode.LOCAL, "fake", "memory",
                    List.of(), Map.of(), null, 0, AgentLimits.defaults(),
                    Instant.now(), Instant.now());

            FactsService.FactsUpdate update = facts.update(
                    session, "Срок — 15 декабря. Приняли SQLite и пилот.", event -> {
                    });

            FactsService.FactsUpdate skipped = facts.update(
                    session, "Что сейчас записано в факте «срок»? Ответь только значением.",
                    event -> {
                    });
            require(skipped.extracted().isEmpty(), "memory question is not a fact");

            require(update.session().facts().isEmpty(), "memory does not touch facts map");
            require(update.extracted().containsKey("срок"), "extracted срок");
            require(update.extracted().get("принятые решения").size() == 2,
                    "extracted list");

            memory.applyExtracted("s1", update.extracted(), update.recordedAt(), null);
            require(store.find(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE, "срок")
                    .orElseThrow().kind() == MemoryKind.SINGLE, "single fact");
            require(store.find(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE,
                    "принятые решения").orElseThrow().kind() == MemoryKind.LIST,
                    "list fact");
            require(store.find(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE,
                    "принятые решения").orElseThrow().value().contains("SQLite"),
                    "list item");

            System.out.println("FactsMemorySelfTest OK");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class FakeModel implements ModelPort {
        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return new ChatResult(
                    "{\"срок\":\"15 декабря\",\"принятые решения\":[\"SQLite\",\"пилот\"]}",
                    List.of(), "stop", new Usage(10, 5, null, 5L));
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            return chat(command);
        }
    }
}
