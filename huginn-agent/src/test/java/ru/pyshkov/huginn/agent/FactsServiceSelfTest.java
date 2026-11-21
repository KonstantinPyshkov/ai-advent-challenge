package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.FactsService;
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

public final class FactsServiceSelfTest {

    public static void main(String[] args) {
        AgentSession session = new AgentSession(
                "s", "test", Mode.LOCAL, "fake", "facts",
                List.of(), Map.of(), null, 0, AgentLimits.defaults(),
                Instant.now(), Instant.now());
        FactsService service = new FactsService(new FakeModel());
        List<AgentEvent> events = new ArrayList<>();
        FactsService.FactsUpdate result = service.update(
                session, "Проект Huginn, бюджет 300000 рублей, дедлайн 20 ноября.", events::add);

        require("Huginn".equals(result.session().facts().get("проект")), "project missing");
        require("300000 рублей".equals(result.session().facts().get("бюджет")),
                "budget missing");
        require(result.extracted().containsKey("проект"), "extracted project missing");
        require(events.stream().anyMatch(e -> e instanceof AgentEvent.FactsUpdated),
                "facts event missing");
        System.out.println("FactsServiceSelfTest OK");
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
                    "{\"проект\":\"Huginn\",\"бюджет\":\"300000 рублей\"}",
                    List.of(), "stop", new Usage(10, 5, null, 5L));
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            return chat(command);
        }
    }
}
