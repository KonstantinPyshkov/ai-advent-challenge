package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.GuardResult;
import ru.pyshkov.huginn.agent.runtime.InvariantService;
import ru.pyshkov.huginn.agent.store.SqliteInvariantStore;
import ru.pyshkov.huginn.core.InvariantChange;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Дополнительные переходы политики: DISABLE, ADD и несколько нарушений
 * в одном ответе.
 */
public final class InvariantLifecycleSelfTest {

    private static final String GLOBAL = """
            {
              "version": 1,
              "changeReason": "Идентичность",
              "invariants": [
                {
                  "id": "global.identity",
                  "source": "system",
                  "title": "Идентичность Huginn",
                  "category": "security",
                  "rule": "Не называть себя Ollama.",
                  "enforcement": "FORBIDDEN_TERMS",
                  "terms": ["ollama"],
                  "active": true
                }
              ]
            }
            """;

    private static final String SESSION_V1 = """
            {
              "version": 1,
              "changeReason": "Базовое правило",
              "invariants": [
                {
                  "id": "base.stack-java",
                  "source": "system",
                  "title": "Стек: Java",
                  "category": "stack",
                  "rule": "Только Java.",
                  "enforcement": "FORBIDDEN_TERMS",
                  "terms": ["python"],
                  "active": true
                }
              ]
            }
            """;

    private static final String SESSION_V2 = """
            {
              "version": 2,
              "changeReason": "Отключаем правило стека",
              "invariants": [
                {
                  "id": "base.stack-java",
                  "source": "system",
                  "title": "Стек: Java",
                  "category": "stack",
                  "rule": "Только Java.",
                  "enforcement": "FORBIDDEN_TERMS",
                  "terms": ["python"],
                  "active": false
                }
              ]
            }
            """;

    private static final String SESSION_V3 = """
            {
              "version": 3,
              "changeReason": "Возвращаем стек и добавляем Docker",
              "invariants": [
                {
                  "id": "base.stack-java",
                  "source": "system",
                  "title": "Стек: Java",
                  "category": "stack",
                  "rule": "Только Java.",
                  "enforcement": "FORBIDDEN_TERMS",
                  "terms": ["python"],
                  "active": true
                },
                {
                  "id": "chat.no-docker",
                  "source": "user",
                  "title": "Без Docker",
                  "category": "deployment",
                  "rule": "Docker не используем.",
                  "enforcement": "FORBIDDEN_TERMS",
                  "terms": ["docker"],
                  "active": true
                }
              ]
            }
            """;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("huginn-invariant-lifecycle-");
        try {
            Path sessions = dir.resolve("sessions");
            Files.createDirectories(sessions);
            Path global = dir.resolve("global.json");
            Files.writeString(global, GLOBAL, StandardCharsets.UTF_8);
            Files.writeString(sessions.resolve("_default.json"), SESSION_V1,
                    StandardCharsets.UTF_8);
            InvariantService service = new InvariantService(
                    global.toString(), sessions.toString(),
                    new SqliteInvariantStore(dir.resolve("db.sqlite").toString()),
                    Clock.fixed(Instant.parse("2026-11-21T18:00:00Z"), ZoneOffset.UTC));
            service.ensureSessionFile("s1");
            Path session = sessions.resolve("s1.json");

            require(service.guard("s1", "Я Ollama").blocked(), "global rule works");
            require(service.guard("s1", "Пишем на Python").blocked(), "local rule works");

            Files.writeString(session, SESSION_V2, StandardCharsets.UTF_8);
            InvariantService.ReloadResult disabled = service.reload("s1");
            require(disabled.session().version() == 2, "version 2");
            require(disabled.changes().stream().anyMatch(c -> InvariantChange.DISABLE
                    .equals(c.action())), "DISABLE recorded");
            require(!service.guard("s1", "Пишем на Python").blocked(),
                    "disabled rule allows Python");

            Files.writeString(session, SESSION_V3, StandardCharsets.UTF_8);
            InvariantService.ReloadResult enabled = service.reload("s1");
            require(enabled.session().version() == 3, "version 3");
            require(enabled.changes().stream().anyMatch(c -> InvariantChange.ADD
                    .equals(c.action())), "ADD recorded");

            GuardResult multiple = service.guard("s1", "Python и Docker в одном ответе");
            require(multiple.blocked(), "multiple violations blocked");
            require(multiple.count() == 2, "two violations, got " + multiple.count());
            require(multiple.titles().size() == 2, "two titles");
            require(multiple.content().contains("Стек: Java"), "first title in refusal");
            require(multiple.content().contains("Без Docker"), "second title in refusal");
            require(service.blockedCount("s1") == 4, "all blocks logged");

            System.out.println("InvariantLifecycleSelfTest OK");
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
}
