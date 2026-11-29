package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
import ru.pyshkov.huginn.agent.tool.CalculatorTool;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.ToolCall;
import ru.pyshkov.huginn.core.Usage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class AgentRuntimeSelfTest {

    public static void main(String[] args) {
        DefaultAgentRuntime runtime = new DefaultAgentRuntime(
                new FakeModel(), ToolCatalog.ofLocal(List.of(new CalculatorTool())));
        AgentSession session = new AgentSession(
                "s", "test", Mode.LOCAL, "fake", "full",
                List.of(), java.util.Map.of(), null, 0, AgentLimits.defaults(),
                Instant.now(), Instant.now());
        List<AgentEvent> events = new ArrayList<>();
        var result = runtime.run(session, "Сколько 2+2?", events::add);
        require("4".equals(result.content()), "content=" + result.content());
        require(result.session().messages().size() == 4, "messages=" + result.session().messages().size());
        require(result.session().messages().stream()
                        .anyMatch(m -> m.role() == Role.TOOL && "4".equals(m.content())),
                "tool result missing");
        require(events.stream().anyMatch(e -> e instanceof AgentEvent.ToolResultReady),
                "tool event missing");
        System.out.println("AgentRuntimeSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class FakeModel implements ModelPort {
        private int calls;

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(true, false, true, false, false, false), 8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return chat(command, e -> {
            });
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            calls++;
            if (calls == 1) {
                var node = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
                node.put("expression", "2+2");
                return new ChatResult("", List.of(new ToolCall("c1", "calculator", node)),
                        "stop", new Usage(10, 5, null, 10L));
            }
            return new ChatResult("4", List.of(), "stop", new Usage(10, 1, null, 10L));
        }
    }
}
