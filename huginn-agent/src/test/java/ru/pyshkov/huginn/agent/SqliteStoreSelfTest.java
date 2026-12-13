package ru.pyshkov.huginn.agent;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import ru.pyshkov.huginn.agent.store.SqliteConversationStore;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.MessageStatus;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.ToolCall;
import ru.pyshkov.huginn.core.Usage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class SqliteStoreSelfTest {

    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("huginn-store-", ".db");
        try {
            AgentSession session = session();
            SqliteConversationStore store = new SqliteConversationStore(db.toString());
            store.create(session);

            SqliteConversationStore reopened = new SqliteConversationStore(db.toString());
            AgentSession loaded = reopened.find(session.id()).orElseThrow();
            require(loaded.messages().size() == 4, "messages=" + loaded.messages().size());
            require(loaded.messages().get(1).toolCalls().size() == 1, "tool call missing");
            require("current_time".equals(loaded.messages().get(2).toolName()), "tool name missing");
            require(loaded.messages().get(1).usage() != null, "usage missing");
            require(loaded.messages().get(1).usage().totalTokens() == 120, "usage mismatch");
            require("call-1".equals(loaded.messages().get(2).toolCallId()), "tool call id missing");
            require(reopened.list().size() == 1, "session list");

            // Статус частичного ответа переживает запись и чтение (День 27).
            Instant now = Instant.parse("2026-11-15T12:00:00Z");
            AgentSession partial = new AgentSession("s2", "частичный", Mode.LOCAL,
                    "qwen3.5:9b-mlx", "full",
                    List.of(new AgentMessage("p1", Role.USER, "Вопрос", List.of(),
                                    null, null, null, now),
                            new AgentMessage("p2", Role.ASSISTANT, "abc", List.of(),
                                    null, null, null, now, MessageStatus.INTERRUPTED)),
                    Map.of(), null, 0, AgentLimits.defaults(), now, now);
            reopened.create(partial);
            AgentSession partialRead = reopened.find("s2").orElseThrow();
            require(partialRead.messages().get(0).status() == null,
                    "обычное сообщение не должно иметь статуса");
            require(partialRead.messages().get(1).status() == MessageStatus.INTERRUPTED,
                    "статус после чтения: " + partialRead.messages().get(1).status());
            require("abc".equals(partialRead.messages().get(1).content()),
                    "текст частичного ответа");

            reopened.delete(session.id());
            require(reopened.find(session.id()).isEmpty(), "delete failed");
            System.out.println("SqliteStoreSelfTest OK");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static AgentSession session() {
        Instant now = Instant.parse("2026-11-15T12:00:00Z");
        AgentMessage user = new AgentMessage(
                "m1", Role.USER, "Который час?", List.of(), null, null, null, now);
        ToolCall call = new ToolCall(
                "call-1", "current_time", JsonNodeFactory.instance.objectNode());
        AgentMessage assistant = new AgentMessage(
                "m2", Role.ASSISTANT, "", List.of(call), null, null,
                new Usage(100, 20, null, 10L), now);
        AgentMessage tool = new AgentMessage(
                "m3", Role.TOOL, "15:00", List.of(), "call-1", "current_time", null, now);
        AgentMessage finalMessage = new AgentMessage(
                "m4", Role.ASSISTANT, "Сейчас 15:00", List.of(), null, null, null, now);
        return new AgentSession(
                "s1", "test", Mode.LOCAL, "qwen3.5:9b-mlx", "full",
                List.of(user, assistant, tool, finalMessage), Map.of(), null, 0,
                AgentLimits.defaults(), now, now);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
