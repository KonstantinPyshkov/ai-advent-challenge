package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Usage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public final class ContextOverflowSelfTest {

    public static void main(String[] args) {
        FakeModel model = new FakeModel();
        DefaultAgentRuntime runtime = new DefaultAgentRuntime(
                model, ToolCatalog.ofLocal(List.of()));
        AgentSession session = new AgentSession(
                "s", "test", Mode.LOCAL, "fake", "full",
                List.of(), Map.of(), null, 0, AgentLimits.defaults(),
                Instant.now(), Instant.now());
        List<AgentEvent> events = new ArrayList<>();
        runtime.run(session, "x".repeat(500), events::add);
        require(model.calls == 1, "model must be called");
        require(events.stream().anyMatch(e -> e instanceof AgentEvent.ContextWarning),
                "context warning missing");
        System.out.println("ContextOverflowSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeModel implements ModelPort {
        private int calls;

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    10, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            calls++;
            return new ChatResult("ok", List.of(), "stop", new Usage(1, 1, null, 1L));
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            return chat(command);
        }
    }
}
