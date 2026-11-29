package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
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

/** Ответ на вопрос о составе MCP гарантированно содержит список методов. */
public final class McpCatalogAnswerSelfTest {

    private static final String CATALOG = """
            MCP-серверы: подключено 2 из 2, методов 2.
            - cbr: get_rate
            - travel: travel__route_distance
            """;

    public static void main(String[] args) {
        ToolCatalog catalog = new ToolCatalog(List.of(), () -> "", () -> CATALOG);
        DefaultAgentRuntime runtime = new DefaultAgentRuntime(
                new ShortModel(), catalog, java.time.Clock.systemDefaultZone(), "",
                ru.pyshkov.huginn.core.AgentSettings.defaults(),
                null, null, null, null, 320);

        AgentSession ask = session("s1");
        var answer = runtime.run(ask,
                "Какие MCP-серверы подключены и какие методы у них есть?", event -> {
                });
        require(answer.content().contains("MCP-серверы: подключено 2 из 2"),
                "нет заголовка каталога: " + answer.content());
        require(answer.content().contains("cbr: get_rate"), "нет cbr: " + answer.content());
        require(answer.content().contains("travel__route_distance"),
                "имя travel испорчено: " + answer.content());

        CapturingModel capturing = new CapturingModel("Подключено 2 MCP-сервера.");
        DefaultAgentRuntime captureRuntime = new DefaultAgentRuntime(
                capturing, catalog, java.time.Clock.systemDefaultZone(), "",
                ru.pyshkov.huginn.core.AgentSettings.defaults(),
                null, null, null, null, 320);
        captureRuntime.run(session("s3"),
                "Какие методы у MCP-серверов?", event -> {
                });
        require(!capturing.commands.isEmpty(), "модель не вызвана");
        require(capturing.commands.get(0).messages().stream()
                        .anyMatch(message -> "mcp-catalog".equals(message.id())),
                "нет системного блока mcp-catalog");

        DefaultAgentRuntime partialRuntime = new DefaultAgentRuntime(
                new PartialModel(), catalog, java.time.Clock.systemDefaultZone(), "",
                ru.pyshkov.huginn.core.AgentSettings.defaults(),
                null, null, null, null, 320);
        var partial = partialRuntime.run(session("s4"),
                "Какие MCP-серверы подключены?", event -> {
                });
        require(partial.content().contains("MCP-серверы: подключено 2 из 2"),
                "частичный список не дополнен: " + partial.content());

        DefaultAgentRuntime headerRuntime = new DefaultAgentRuntime(
                new HeaderOnlyModel(), catalog, java.time.Clock.systemDefaultZone(), "",
                ru.pyshkov.huginn.core.AgentSettings.defaults(),
                null, null, null, null, 320);
        var headerOnly = headerRuntime.run(session("s5"),
                "Какие MCP-серверы подключены?", event -> {
                });
        require(headerOnly.content().contains("cbr: get_rate")
                        && headerOnly.content().contains("travel__route_distance"),
                "заголовок без методов не дополнен: " + headerOnly.content());

        AgentSession plain = session("s2");
        var plainAnswer = runtime.run(plain, "привет", event -> {
        });
        require(!plainAnswer.content().contains("MCP-серверы: подключено"),
                "каталог добавлен к обычному вопросу: " + plainAnswer.content());
        System.out.println("McpCatalogAnswerSelfTest OK");
    }

    private static AgentSession session(String id) {
        return new AgentSession(id, "test", Mode.LOCAL, "fake", "full",
                List.of(), java.util.Map.of(), null, 0, AgentLimits.defaults(),
                Instant.now(), Instant.now());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class CapturingModel implements ModelPort {
        private final String answer;
        private final List<ChatCommand> commands = new java.util.ArrayList<>();

        private CapturingModel(String answer) {
            this.answer = answer;
        }

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "fake", "fake", Mode.LOCAL,
                    new ModelCapabilities(true, false, false, false, false, false),
                    null, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            commands.add(command);
            return new ChatResult(answer, List.of(), "stop",
                    new Usage(10, 10, null, 5L));
        }
    }

    private static final class PartialModel implements ModelPort {
        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "fake", "fake", Mode.LOCAL,
                    new ModelCapabilities(true, false, false, false, false, false),
                    null, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return new ChatResult("Вот travel__route_distance.", List.of(), "stop",
                    new Usage(10, 10, null, 5L));
        }
    }

    private static final class HeaderOnlyModel implements ModelPort {
        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "fake", "fake", Mode.LOCAL,
                    new ModelCapabilities(true, false, false, false, false, false),
                    null, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return new ChatResult("MCP-серверы: подключено 2 из 2, методов 2.",
                    List.of(), "stop", new Usage(10, 10, null, 5L));
        }
    }

    private static final class ShortModel implements ModelPort {
        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "fake", "fake", Mode.LOCAL,
                    new ModelCapabilities(true, false, false, false, false, false),
                    null, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return new ChatResult("Подключено 2 MCP-сервера.",
                    List.of(), "stop", new Usage(10, 10, null, 5L));
        }
    }
}
