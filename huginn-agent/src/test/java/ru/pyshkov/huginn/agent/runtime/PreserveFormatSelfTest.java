package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.AgentSettings;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Самотест режима сохранения форматирования для RAG-ответов. */
public final class PreserveFormatSelfTest {

    private static final String RAW = """
            ## Ответ
            Москва основана в 1147 году.

            Источники:
            [1] data/a.md · Глава · c1

            Цитаты:
            [1] «Москва основана в 1147 году»
            """;

    public static void main(String[] args) {
        preserveFormatKeepsMarkupAndLength();
        withoutPreserveFormatShortens();
        defaultOverloadKeepsOldBehavior();
        detailedPromptHasNoShortClause();
        System.out.println("PreserveFormatSelfTest OK");
    }

    private static void preserveFormatKeepsMarkupAndLength() {
        CapturingModel model = new CapturingModel();
        DefaultAgentRuntime runtime = runtime(model);
        var result = runtime.run(session(), "Вопрос", "RAG-БЛОК", event -> {
        }, true);

        require(result.content().equals(RAW), "ответ изменён: " + result.content());
        require(result.content().contains("\n"), "потеряны переводы строк");
        require(result.content().contains("Источники:"), "потеряны источники");
        require(!result.content().endsWith("…"), "ответ обрезан");
        require(result.session().messages().get(result.session().messages().size() - 1)
                        .content().equals(RAW),
                "в историю сохранён не сырой ответ");
        require(model.commands.size() == 1, "вызовов модели: " + model.commands.size());
        ChatCommand command = model.commands.get(0);
        String system = system(command);
        require(system.contains("Ты Huginn"), "нет системного промпта");
        require(!system.contains("не более 280"), "short-клауза осталась");
        require(!system.contains("Формат ответа обязателен"), "short-клауза осталась");
        require(command.messages().stream().anyMatch(message ->
                        "rag-context".equals(message.id())
                                && "RAG-БЛОК".equals(message.content())),
                "нет RAG-блока");
    }

    private static void withoutPreserveFormatShortens() {
        CapturingModel model = new CapturingModel();
        DefaultAgentRuntime runtime = runtime(model);
        var result = runtime.run(session(), "Вопрос", "RAG-БЛОК", event -> {
        }, false);

        require(!result.content().equals(RAW), "ответ не сокращён");
        require(!result.content().contains("\n"), "переводы строк не убраны");
        require(result.content().endsWith("…"), "нет многоточия: " + result.content());
        require(result.content().length() <= 41, "ответ длиннее лимита: " + result.content());
        require(!result.content().contains("##"), "Markdown-заголовок остался");
    }

    private static void defaultOverloadKeepsOldBehavior() {
        CapturingModel model = new CapturingModel();
        DefaultAgentRuntime runtime = runtime(model);
        var result = runtime.run(session(), "Вопрос", "RAG-БЛОК", event -> {
        });

        require(result.content().endsWith("…"), "4-аргументный run не сократил ответ");
        require(result.content().length() <= 41, "ответ длиннее лимита: " + result.content());
    }

    private static void detailedPromptHasNoShortClause() {
        String detailed = DefaultAgentRuntime.withoutShortAnswerClause(
                DefaultAgentRuntime.systemPrompt("short"));
        require(detailed.contains("Ты Huginn"), "потерян основной промпт");
        require(!detailed.contains("Формат ответа обязателен"), "short-клауза осталась");
        require(DefaultAgentRuntime.systemPrompt("detailed").strip().equals(detailed),
                "detailed-промпт отличается от статического");
    }

    private static String system(ChatCommand command) {
        return command.messages().stream()
                .filter(message -> message.role() == Role.SYSTEM
                        && "system".equals(message.id()))
                .map(AgentMessage::content)
                .findFirst()
                .orElse("");
    }

    private static DefaultAgentRuntime runtime(ModelPort model) {
        return new DefaultAgentRuntime(model, ToolCatalog.ofLocal(List.of()),
                Clock.systemDefaultZone(), DefaultAgentRuntime.systemPrompt("short"),
                AgentSettings.defaults(), null, null, null, null, 40);
    }

    private static AgentSession session() {
        return new AgentSession("s", "test", Mode.LOCAL, "fake", "full",
                List.of(), Map.of(), null, 0, AgentLimits.defaults(),
                Instant.now(), Instant.now());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class CapturingModel implements ModelPort {

        private final List<ChatCommand> commands = new ArrayList<>();

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, false, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            commands.add(command);
            return new ChatResult(RAW, List.of(), "stop", null);
        }
    }
}
