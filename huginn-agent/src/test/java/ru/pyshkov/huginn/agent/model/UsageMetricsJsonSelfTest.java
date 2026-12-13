package ru.pyshkov.huginn.agent.model;

import ru.pyshkov.huginn.agent.store.SqliteConversationStore;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.Usage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Самотест сохранения и чтения метрик модели через SQLite-хранилище сессий. */
public final class UsageMetricsJsonSelfTest {

    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("huginn-usage-metrics-", ".db");
        try {
            ModelMetrics metrics = new ModelMetrics(
                    300, 100, 400, 900, 12, 12, 20, 4096,
                    "qwen3:8b", "30m", 5_000_000_000L);
            Usage usage = new Usage(12, 20, null, 950L, metrics);
            Instant now = Instant.parse("2026-12-13T10:00:00Z");
            AgentSession session = new AgentSession(
                    "s1", "test", Mode.LOCAL, "qwen3:8b", "full",
                    List.of(new AgentMessage("m1", Role.ASSISTANT, "ответ", List.of(),
                            null, null, usage, now)),
                    Map.of(), null, 0, AgentLimits.defaults(), now, now);

            SqliteConversationStore store = new SqliteConversationStore(db.toString());
            store.create(session);

            SqliteConversationStore reopened = new SqliteConversationStore(db.toString());
            AgentSession loaded = reopened.find("s1").orElseThrow();
            require(loaded.messages().size() == 1,
                    "messages: " + loaded.messages().size());
            Usage loadedUsage = loaded.messages().get(0).usage();
            require(loadedUsage != null, "usage не сохранился");
            require(loadedUsage.metrics() != null, "usage.metrics не сохранились");
            require(loadedUsage.metrics().evalMs() == 400,
                    "evalMs: " + loadedUsage.metrics().evalMs());
            require(loadedUsage.metrics().loadMs() == 300,
                    "loadMs: " + loadedUsage.metrics().loadMs());
            require(loadedUsage.metrics().promptEvalMs() == 100,
                    "promptEvalMs: " + loadedUsage.metrics().promptEvalMs());
            require(loadedUsage.metrics().totalMs() == 900,
                    "totalMs: " + loadedUsage.metrics().totalMs());
            require(loadedUsage.metrics().firstTokenMs() == 12,
                    "firstTokenMs: " + loadedUsage.metrics().firstTokenMs());
            require(loadedUsage.metrics().promptEvalCount() == 12,
                    "promptEvalCount: " + loadedUsage.metrics().promptEvalCount());
            require(loadedUsage.metrics().evalCount() == 20,
                    "evalCount: " + loadedUsage.metrics().evalCount());
            require(loadedUsage.metrics().numCtx() == 4096,
                    "numCtx: " + loadedUsage.metrics().numCtx());
            require("qwen3:8b".equals(loadedUsage.metrics().model()),
                    "model: " + loadedUsage.metrics().model());
            require("30m".equals(loadedUsage.metrics().keepAlive()),
                    "keepAlive: " + loadedUsage.metrics().keepAlive());
            require(loadedUsage.metrics().modelSizeBytes() == 5_000_000_000L,
                    "modelSizeBytes: " + loadedUsage.metrics().modelSizeBytes());
            require(Math.abs(loadedUsage.tokensPerSecond() - 50.0) < 1e-9,
                    "tokensPerSecond: " + loadedUsage.tokensPerSecond());
        } finally {
            Files.deleteIfExists(db);
        }
        System.out.println("UsageMetricsJsonSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
