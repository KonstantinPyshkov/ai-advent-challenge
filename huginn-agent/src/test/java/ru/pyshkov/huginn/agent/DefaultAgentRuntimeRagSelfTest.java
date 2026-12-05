package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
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

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Самотест передачи RAG-блока в агентный цикл.
 *
 * <p>Фейковая модель захватывает {@link ChatCommand}: блок должен попасть в
 * системные сообщения ровно один раз при передаче и отсутствовать без него.
 * Старая перегрузка {@code run} продолжает работать, а сам блок не сохраняется
 * в сообщения сессии.</p>
 */
public final class DefaultAgentRuntimeRagSelfTest {

    private static final String RAG_BLOCK = "RAG-КОНТЕКСТ-СЕЛФТЕСТ";

    public static void main(String[] args) {
        withBlock();
        withoutBlock();
        oldOverloadStillWorks();
        System.out.println("DefaultAgentRuntimeRagSelfTest OK");
    }

    private static void withBlock() {
        CapturingModel model = new CapturingModel();
        DefaultAgentRuntime runtime = runtime(model);
        List<AgentMessage> sessionMessages = new ArrayList<>();

        var result = runtime.run(session(), "Вопрос с RAG", RAG_BLOCK, event -> {
        });

        require("ответ".equals(result.content()), "content=" + result.content());
        require(model.commands.size() == 1, "вызовов модели: " + model.commands.size());
        ChatCommand command = model.commands.get(0);
        long blockCount = command.messages().stream()
                .filter(message -> message.role() == Role.SYSTEM
                        && RAG_BLOCK.equals(message.content()))
                .count();
        require(blockCount == 1, "RAG-блок в системных сообщениях: " + blockCount);
        require(command.messages().stream().anyMatch(message ->
                        "rag-context".equals(message.id())
                                && message.role() == Role.SYSTEM
                                && RAG_BLOCK.equals(message.content())),
                "нет сообщения rag-context");
        require(command.messages().stream().anyMatch(message ->
                        Role.USER == message.role()
                                && "Вопрос с RAG".equals(message.content())),
                "нет пользовательского сообщения");

        sessionMessages.addAll(result.session().messages());
        require(sessionMessages.stream().noneMatch(message ->
                        RAG_BLOCK.equals(message.content())),
                "RAG-блок сохранился в сообщения сессии");
        require(sessionMessages.stream().noneMatch(message -> message.role() == Role.SYSTEM),
                "в сообщениях сессии появилось системное сообщение");
    }

    private static void withoutBlock() {
        CapturingModel model = new CapturingModel();
        DefaultAgentRuntime runtime = runtime(model);

        var result = runtime.run(session(), "Вопрос без RAG", "", event -> {
        });

        require("ответ".equals(result.content()), "content=" + result.content());
        ChatCommand command = model.commands.get(0);
        require(command.messages().stream().noneMatch(message ->
                        "rag-context".equals(message.id())),
                "rag-context появился при пустом блоке");
        require(command.messages().stream().noneMatch(message ->
                        RAG_BLOCK.equals(message.content())),
                "RAG-блок появился без передачи");
    }

    private static void oldOverloadStillWorks() {
        CapturingModel model = new CapturingModel();
        DefaultAgentRuntime runtime = runtime(model);

        var result = runtime.run(session(), "Старый вызов", event -> {
        });

        require("ответ".equals(result.content()), "content=" + result.content());
        require(result.session().messages().size() == 2,
                "сообщений сессии: " + result.session().messages().size());
        ChatCommand command = model.commands.get(0);
        require(command.messages().stream().noneMatch(message ->
                        "rag-context".equals(message.id())),
                "старый run добавил rag-context");
    }

    private static DefaultAgentRuntime runtime(ModelPort model) {
        return new DefaultAgentRuntime(model, ToolCatalog.ofLocal(List.of()));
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
            return new ChatResult("ответ", List.of(), "stop", null);
        }
    }
}
