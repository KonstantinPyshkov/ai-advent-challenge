package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.SummaryService;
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
import ru.pyshkov.huginn.core.Usage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public final class SummaryServiceSelfTest {

    public static void main(String[] args) {
        List<AgentMessage> messages = new ArrayList<>();
        Instant now = Instant.now();
        for (int i = 0; i < 30; i++) {
            messages.add(new AgentMessage(
                    "m" + i, i % 2 == 0 ? Role.USER : Role.ASSISTANT,
                    "message " + i, List.of(), null, null, null, now));
        }
        AgentSession session = new AgentSession(
                "s", "test", Mode.LOCAL, "fake", "summary", messages,
                Map.of(), null, 0, AgentLimits.defaults(), now, now);
        FakeModel model = new FakeModel();
        SummaryService service = new SummaryService(model, 6, 10);
        List<AgentEvent> events = new ArrayList<>();
        AgentSession updated = service.update(session, events::add);

        require(model.calls == 1, "summary model calls=" + model.calls);
        require(updated.summaryThrough() == 24, "through=" + updated.summaryThrough());
        require(updated.summary() != null && updated.summary().contains("summary"),
                "summary missing");
        require(events.stream().anyMatch(e -> e instanceof AgentEvent.SummaryUpdated),
                "summary event missing");
        System.out.println("SummaryServiceSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class FakeModel implements ModelPort {
        private int calls;

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            calls++;
            return new ChatResult("summary of previous messages", List.of(), "stop",
                    new Usage(20, 5, null, 5L));
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            return chat(command);
        }
    }
}
