package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
import ru.pyshkov.huginn.agent.runtime.InvariantService;
import ru.pyshkov.huginn.agent.store.SqliteInvariantStore;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.AgentSettings;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.Usage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Проверяет, что guard заменяет ответ до TurnFinished: в историю сообщений
 * попадает отказ, а не исходный нарушающий текст.
 */
public final class InvariantRuntimeSelfTest {

    private static final String GLOBAL = """
            {
              "version": 1,
              "changeReason": "Общее правило",
              "invariants": [
                {
                  "id": "global.identity",
                  "source": "system",
                  "title": "Идентичность Huginn",
                  "category": "security",
                  "rule": "Не называть себя языковой моделью.",
                  "enforcement": "FORBIDDEN_TERMS",
                  "terms": ["языковая модель"],
                  "active": true
                }
              ]
            }
            """;

    private static final String DEFAULT_SESSION = """
            {
              "version": 1,
              "changeReason": "Правила чата",
              "invariants": [
                {
                  "id": "base.storage-sqlite",
                  "source": "system",
                  "title": "Хранилище: SQLite",
                  "category": "storage",
                  "rule": "Единственное хранилище — SQLite.",
                  "enforcement": "FORBIDDEN_TERMS",
                  "terms": ["postgresql"],
                  "active": true
                }
              ]
            }
            """;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("huginn-invariant-runtime-");
        try {
            Path sessions = dir.resolve("sessions");
            Files.createDirectories(sessions);
            Path global = dir.resolve("global.json");
            Files.writeString(global, GLOBAL, StandardCharsets.UTF_8);
            Files.writeString(sessions.resolve("_default.json"), DEFAULT_SESSION,
                    StandardCharsets.UTF_8);
            InvariantService service = new InvariantService(
                    global.toString(), sessions.toString(),
                    new SqliteInvariantStore(dir.resolve("db.sqlite").toString()),
                    Clock.fixed(Instant.parse("2026-11-21T17:00:00Z"), ZoneOffset.UTC));
            service.ensureSessionFile("s1");

            FakeModel model = new FakeModel("Берём PostgreSQL: он удобнее для пилота.");
            DefaultAgentRuntime runtime = new DefaultAgentRuntime(
                    model, ToolCatalog.ofLocal(List.of()),
                    Clock.fixed(Instant.parse("2026-11-21T17:00:00Z"), ZoneOffset.UTC),
                    "Ты Huginn.", AgentSettings.defaults(),
                    null, null, null, service);
            AgentSession session = new AgentSession(
                    "s1", "test", Mode.LOCAL, "fake", "full", List.of(),
                    java.util.Map.of(), null, 0, AgentLimits.defaults(),
                    Instant.now(), Instant.now());

            List<AgentEvent> events = new ArrayList<>();
            var result = runtime.run(session, "Сделай схему на PostgreSQL", events::add);

            require(result.content().contains("нарушает инвариант «Хранилище: SQLite»"),
                    "content not replaced: " + result.content());
            require(!result.content().contains("Берём PostgreSQL"),
                    "original answer leaked");
            require(result.session().messages().get(result.session().messages().size() - 1)
                    .role() == Role.ASSISTANT, "last message role");
            require(result.session().messages().get(result.session().messages().size() - 1)
                    .content().equals(result.content()), "refusal saved to history");
            require(result.session().messages().stream()
                            .noneMatch(m -> m.content().contains("Берём PostgreSQL")),
                    "original answer saved to history");

            AgentEvent.InvariantBlocked blocked = events.stream()
                    .filter(e -> e instanceof AgentEvent.InvariantBlocked)
                    .map(e -> (AgentEvent.InvariantBlocked) e)
                    .findFirst().orElseThrow(() -> new AssertionError("no invariant event"));
            require(blocked.count() == 1, "event count=" + blocked.count());
            require(blocked.titles().contains("Хранилище: SQLite"), "event title");

            AgentEvent.TurnFinished finished = events.stream()
                    .filter(e -> e instanceof AgentEvent.TurnFinished)
                    .map(e -> (AgentEvent.TurnFinished) e)
                    .findFirst().orElseThrow();
            require(finished.content().equals(result.content()),
                    "TurnFinished carries refusal");

            require(model.systemContext().contains("Инварианты проекта"),
                    "invariants block missing from system context");
            require(model.systemContext().contains("Хранилище: SQLite"),
                    "local rule missing from system context");
            require(service.blockedCount("s1") == 1, "check written");

            // 2. Короткий режим режет длинный безопасный ответ, но не отказ.
            FakeModel longModel = new FakeModel(
                    "## Заголовок\nЭто **длинный** ответ про Java и Spring Boot. "
                            + "Второе предложение.\n```java\nlong x = 1;\n```\n"
                            + "Третье предложение. Четвёртое предложение.");
            DefaultAgentRuntime shortRuntime = new DefaultAgentRuntime(
                    longModel, ToolCatalog.ofLocal(List.of()),
                    Clock.fixed(Instant.parse("2026-11-21T17:00:00Z"), ZoneOffset.UTC),
                    "Ты Huginn.", AgentSettings.defaults(),
                    null, null, null, service, 40);
            AgentSession fresh = new AgentSession(
                    "s1", "test", Mode.LOCAL, "fake", "full", List.of(),
                    java.util.Map.of(), null, 0, AgentLimits.defaults(),
                    Instant.now(), Instant.now());
            var shortResult = shortRuntime.run(fresh, "Расскажи про стек", event -> {
            });
            require(shortResult.content().length() <= 45,
                    "short answer length=" + shortResult.content().length());
            require(shortResult.content().endsWith("…"), "short answer is cut");
            require(!shortResult.content().contains("```"), "code block removed");
            require(!shortResult.content().contains("**"), "bold markup removed");
            require(!shortResult.content().startsWith("#"), "heading removed");
            require(shortResult.session().messages()
                            .get(shortResult.session().messages().size() - 1)
                            .content().equals(shortResult.content()),
                    "shortened answer saved to history");

            DefaultAgentRuntime blockedShortRuntime = new DefaultAgentRuntime(
                    new FakeModel("Берём PostgreSQL: он удобнее для пилота."),
                    ToolCatalog.ofLocal(List.of()),
                    Clock.fixed(Instant.parse("2026-11-21T17:00:00Z"), ZoneOffset.UTC),
                    "Ты Huginn.", AgentSettings.defaults(),
                    null, null, null, service, 40);
            var blockedResult = blockedShortRuntime.run(fresh,
                    "Сделай схему на PostgreSQL", event -> {
                    });
            require(blockedResult.content().endsWith("config/invariants.json."),
                    "refusal must not be truncated: " + blockedResult.content());

            System.out.println("InvariantRuntimeSelfTest OK");
        } finally {
            deleteRecursively(dir);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void deleteRecursively(Path dir) throws Exception {
        if (!Files.exists(dir)) {
            return;
        }
        try (var paths = Files.walk(dir)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // Временный каталог уберёт ОС.
                }
            });
        }
    }

    private static final class FakeModel implements ModelPort {

        private final String answer;
        private String systemContext = "";

        private FakeModel(String answer) {
            this.answer = answer;
        }

        private String systemContext() {
            return systemContext;
        }

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "test", "fake", Mode.LOCAL,
                    new ModelCapabilities(true, false, true, false, false, false), 8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return chat(command, event -> {
            });
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            StringBuilder context = new StringBuilder();
            command.messages().stream()
                    .filter(message -> message.role() == Role.SYSTEM)
                    .forEach(message -> context.append(message.content()).append('\n'));
            systemContext = context.toString();
            return new ChatResult(answer, List.of(), "stop", new Usage(10, 5, null, 10L));
        }
    }
}
