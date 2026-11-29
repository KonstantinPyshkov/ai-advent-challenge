package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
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
import java.util.List;

/** Короткий режим не должен склеивать слова из-за markdown-звёздочек. */
public final class ShortAnswerMarkupSelfTest {

    public static void main(String[] args) {
        DefaultAgentRuntime runtime = new DefaultAgentRuntime(
                new MarkupModel(), ToolCatalog.ofLocal(List.of()),
                java.time.Clock.systemDefaultZone(), "", ru.pyshkov.huginn.core.AgentSettings.defaults(),
                null, null, null, null, 320);
        AgentSession session = new AgentSession(
                "s", "test", Mode.LOCAL, "fake", "full", List.of(), java.util.Map.of(),
                null, 0, AgentLimits.defaults(), Instant.now(), Instant.now());
        var result = runtime.run(session, "сколько?", event -> {
        });
        require(result.content().contains("стоит 411366 ₽"),
                "потерян пробел после снятия markdown: " + result.content());
        require(!result.content().contains("**"), "звёздочки остались: " + result.content());
        require(result.content().contains("travel__route_distance"),
                "имя server__tool испорчено: " + result.content());

        DefaultAgentRuntime codeRuntime = new DefaultAgentRuntime(
                new CodeBlockModel(), ToolCatalog.ofLocal(List.of()),
                java.time.Clock.systemDefaultZone(), "",
                ru.pyshkov.huginn.core.AgentSettings.defaults(),
                null, null, null, null, 320);
        var code = codeRuntime.run(session(), "код?", event -> {
        });
        require(!code.content().contains("```"), "код-блок остался: " + code.content());
        require(code.content().contains("411366"), "текст код-блока потерян: " + code.content());
        System.out.println("ShortAnswerMarkupSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static AgentSession session() {
        return new AgentSession("s", "test", Mode.LOCAL, "fake", "full",
                List.of(), java.util.Map.of(), null, 0, AgentLimits.defaults(),
                Instant.now(), Instant.now());
    }

    private static final class CodeBlockModel implements ModelPort {
        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "fake", "fake", Mode.LOCAL,
                    new ModelCapabilities(true, false, false, false, false, false),
                    null, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return new ChatResult("```\nПутёвка стоит 411366 ₽.\n```",
                    List.of(), "stop", new Usage(10, 10, null, 5L));
        }
    }

    private static final class MarkupModel implements ModelPort {
        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "fake", "fake", Mode.LOCAL,
                    new ModelCapabilities(true, false, false, false, false, false),
                    null, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return new ChatResult("Путёвка стоит**411366 ₽**, этого недостаточно; "
                    + "travel__route_distance вернул 1540 км.",
                    List.of(), "stop", new Usage(10, 10, null, 5L));
        }
    }
}
