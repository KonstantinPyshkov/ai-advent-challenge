package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.GuardResult;
import ru.pyshkov.huginn.agent.runtime.InvariantService;
import ru.pyshkov.huginn.agent.store.SqliteInvariantStore;
import ru.pyshkov.huginn.core.InvariantChange;
import ru.pyshkov.huginn.core.InvariantCheck;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

public final class InvariantServiceSelfTest {

    private static final String GLOBAL = """
            {
              "version": 1,
              "changeReason": "Общее правило идентичности",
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
              "changeReason": "Базовые правила чата",
              "invariants": [
                {
                  "id": "base.storage-sqlite",
                  "source": "system",
                  "title": "Хранилище: SQLite",
                  "category": "storage",
                  "rule": "Единственное хранилище — SQLite.",
                  "enforcement": "FORBIDDEN_TERMS",
                  "terms": ["postgresql", "postgres"],
                  "active": true
                },
                {
                  "id": "base.pilot-budget",
                  "source": "system",
                  "title": "Бюджет пилота",
                  "category": "business",
                  "rule": "Бюджет пилота не более 300 000 рублей.",
                  "enforcement": "MAX_AMOUNT",
                  "maxAmount": 300000,
                  "contextTerms": ["бюджет", "budget"],
                  "active": true
                }
              ]
            }
            """;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("huginn-invariants-");
        Path db = dir.resolve("invariants.db");
        Path global = dir.resolve("global.json");
        Path sessions = dir.resolve("sessions");
        Files.createDirectories(sessions);
        Files.writeString(global, GLOBAL, StandardCharsets.UTF_8);
        Files.writeString(sessions.resolve("_default.json"), DEFAULT_SESSION,
                StandardCharsets.UTF_8);
        try {
            SqliteInvariantStore store = new SqliteInvariantStore(db.toString());
            InvariantService service = new InvariantService(
                    global.toString(), sessions.toString(), store,
                    Clock.fixed(Instant.parse("2026-11-21T17:00:00Z"), ZoneOffset.UTC));

            // 1. Глобальный файл и шаблон.
            require(service.globalDocument().version() == 1, "global version");
            require(service.view(null).global().count() == 1, "global count");
            service.ensureSessionFile("s1");
            Path sessionFile = sessions.resolve("s1.json");
            require(Files.exists(sessionFile), "session file copied from template");
            InvariantService.View view = service.view("s1");
            require(view.global().count() == 1, "view global");
            require(view.session().count() == 2, "view session");
            require(view.session().version() == 1, "session version");
            require(store.changes(null, 100).size() == 3, "baseline rows");
            require(service.contextBlock("s1").contains("Хранилище: SQLite"),
                    "context block has local rule");

            // 2. Guard: термины, целые слова, бюджет.
            require(!service.guard("s1", "Java 21 и Spring Boot").blocked(), "safe answer");
            GuardResult blocked = service.guard("s1", "Давай используем PostgreSQL");
            require(blocked.blocked(), "postgres blocked");
            require(blocked.content().contains("Хранилище: SQLite"), "refusal names rule");
            require(service.blockedCount("s1") == 1, "check recorded");
            require(!service.guard("s1", "pythonic подход").blocked(),
                    "pythonic is not a whole word");
            require(service.guard("s1", "Бюджет 1 000 000 рублей").blocked(),
                    "budget over limit blocked");
            require(!service.guard("s1", "Бюджет 300 тыс. рублей").blocked(),
                    "budget equal to limit allowed");
            require(service.guard("s1", "Бюджет 400 тыс. рублей").blocked(),
                    "budget 400k blocked");
            require(!service.guard("s1", "Бюджет 250 000 рублей").blocked(),
                    "budget within limit allowed");
            require(service.guard("s1", "Бюджет 1 млн рублей").blocked(),
                    "budget 1m blocked");
            require(service.blockedCount("s1") == 4, "only blocked answers logged");
            List<InvariantCheck> checks = service.checks("s1", 10);
            require(checks.size() == 4, "checks list");
            require(checks.get(0).answerExcerpt().contains("1 млн"), "excerpt saved");

            // 3. Изменение без роста версии отклоняется.
            Files.writeString(sessionFile, """
                    {
                      "version": 1,
                      "changeReason": "Меняем хранилище",
                      "invariants": [
                        {
                          "id": "base.storage-sqlite",
                          "source": "system",
                          "title": "Хранилище: SQLite",
                          "category": "storage",
                          "rule": "SQLite или PostgreSQL.",
                          "enforcement": "FORBIDDEN_TERMS",
                          "terms": ["mysql"],
                          "active": true
                        },
                        {
                          "id": "base.pilot-budget",
                          "source": "system",
                          "title": "Бюджет пилота",
                          "category": "business",
                          "rule": "Бюджет пилота не более 300 000 рублей.",
                          "enforcement": "MAX_AMOUNT",
                          "maxAmount": 300000,
                          "contextTerms": ["бюджет"],
                          "active": true
                        }
                      ]
                    }
                    """, StandardCharsets.UTF_8);
            expectInvalid(() -> service.reload("s1"), "версия не выросла");
            require(service.view("s1").session().version() == 1, "old version kept");
            require(service.guard("s1", "Давай PostgreSQL").blocked(),
                    "old rules still active");

            // 4. Версия 2 применяется, diff пишется в историю.
            Files.writeString(sessionFile, """
                    {
                      "version": 2,
                      "changeReason": "Разрешаем PostgreSQL",
                      "invariants": [
                        {
                          "id": "base.storage-sqlite",
                          "source": "system",
                          "title": "Хранилище: SQLite",
                          "category": "storage",
                          "rule": "SQLite или PostgreSQL.",
                          "enforcement": "FORBIDDEN_TERMS",
                          "terms": ["mysql"],
                          "active": true
                        },
                        {
                          "id": "base.pilot-budget",
                          "source": "system",
                          "title": "Бюджет пилота",
                          "category": "business",
                          "rule": "Бюджет пилота не более 300 000 рублей.",
                          "enforcement": "MAX_AMOUNT",
                          "maxAmount": 300000,
                          "contextTerms": ["бюджет"],
                          "active": true
                        }
                      ]
                    }
                    """, StandardCharsets.UTF_8);
            InvariantService.ReloadResult reloaded = service.reload("s1");
            require(reloaded.session().version() == 2, "version 2 applied");
            require(reloaded.changes().size() == 2, "two changes");
            require(InvariantChange.CHANGE.equals(reloaded.changes().get(0).action()),
                    "change action");
            require(InvariantChange.SCOPE_SESSION.equals(
                    reloaded.changes().get(0).scope()), "change scope");
            require(!service.guard("s1", "Давай PostgreSQL").blocked(),
                    "postgres allowed after reload");
            require(service.history("s1", 50).size() >= 5, "history contains changes");

            // 5. Битый JSON не применяется, версия остаётся 2.
            Files.writeString(sessionFile, "{ это не json", StandardCharsets.UTF_8);
            expectInvalid(() -> service.reload("s1"), "битый JSON");
            require(service.view("s1").session().version() == 2, "version 2 kept");
            require(!service.guard("s1", "PostgreSQL").blocked(),
                    "applied rules still active");

            // 6. Системный инвариант нельзя удалить из файла.
            Files.writeString(sessionFile, """
                    {
                      "version": 3,
                      "changeReason": "Удаляем бюджет",
                      "invariants": [
                        {
                          "id": "base.storage-sqlite",
                          "source": "system",
                          "title": "Хранилище: SQLite",
                          "category": "storage",
                          "rule": "SQLite или PostgreSQL.",
                          "enforcement": "FORBIDDEN_TERMS",
                          "terms": ["mysql"],
                          "active": true
                        }
                      ]
                    }
                    """, StandardCharsets.UTF_8);
            expectInvalid(() -> service.reload("s1"), "нельзя удалить system");

            // 7. Пользовательское правило: ADD и REMOVE.
            Files.writeString(sessionFile, userRuleDocument(3, true), StandardCharsets.UTF_8);
            InvariantService.ReloadResult added = service.reload("s1");
            require(added.session().version() == 3, "version 3");
            require(added.changes().stream().anyMatch(c -> InvariantChange.ADD
                    .equals(c.action())), "ADD recorded");
            require(service.guard("s1", "Возьмём Docker").blocked(), "user rule works");

            Files.writeString(sessionFile, userRuleDocument(4, false), StandardCharsets.UTF_8);
            InvariantService.ReloadResult removed = service.reload("s1");
            require(removed.session().version() == 4, "version 4");
            require(removed.changes().stream().anyMatch(c -> InvariantChange.REMOVE
                    .equals(c.action())), "REMOVE recorded");
            require(!service.guard("s1", "Возьмём Docker").blocked(),
                    "user rule removed");

            // 8. Состояние переживает перезапуск.
            InvariantService restarted = new InvariantService(
                    global.toString(), sessions.toString(), store,
                    Clock.fixed(Instant.parse("2026-11-21T18:00:00Z"), ZoneOffset.UTC));
            require(restarted.view("s1").session().version() == 4,
                    "version restored from sqlite/file");
            require(restarted.view("s1").session().count() == 2, "two rules restored");
            require(restarted.blockedCount("s1") == 6, "checks restored");

            // 9. Нельзя перевести system-правило в source=user и удалить его.
            Files.writeString(sessionFile, sourceChangedDocument(5),
                    StandardCharsets.UTF_8);
            expectInvalid(() -> restarted.reload("s1"),
                    "нельзя менять source system-правила");
            require(restarted.view("s1").session().version() == 4,
                    "version 4 kept after source change");

            // 10. Правка файла при остановленном приложении: версия выросла —
            // изменение применяется на старте и попадает в историю.
            Files.writeString(sessionFile, userRuleDocument(5, true),
                    StandardCharsets.UTF_8);
            InvariantService restartedEdited = new InvariantService(
                    global.toString(), sessions.toString(), store,
                    Clock.fixed(Instant.parse("2026-11-21T18:30:00Z"), ZoneOffset.UTC));
            require(restartedEdited.view("s1").session().version() == 5,
                    "startup applied version 5");
            require(restartedEdited.view("s1").session().count() == 3,
                    "startup applied added rule");
            require(restartedEdited.history("s1", 20).stream()
                            .anyMatch(c -> InvariantChange.ADD.equals(c.action())
                                    && "chat.no-docker".equals(c.invariantId())),
                    "startup diff written to history");
            require(restartedEdited.guard("s1", "Возьмём Docker").blocked(),
                    "startup-applied rule works");

            // 11. Правка без роста версии при старте не применяется:
            // остаётся последний валидный snapshot.
            Files.writeString(sessionFile, userRuleDocument(5, false),
                    StandardCharsets.UTF_8);
            InvariantService stale = new InvariantService(
                    global.toString(), sessions.toString(), store,
                    Clock.fixed(Instant.parse("2026-11-21T19:00:00Z"), ZoneOffset.UTC));
            require(stale.view("s1").session().version() == 5,
                    "startup keeps version 5");
            require(stale.view("s1").session().count() == 3,
                    "startup keeps last valid snapshot");
            require(stale.guard("s1", "Возьмём Docker").blocked(),
                    "snapshot rules still active");

            // 12. Явная очистка политики и отсутствующий файл — «инвариантов нет».
            Files.writeString(sessionFile, """
                    {
                      "version": 6,
                      "changeReason": "Очищаем политику чата",
                      "invariants": []
                    }
                    """, StandardCharsets.UTF_8);
            InvariantService.ReloadResult cleared = stale.reload("s1");
            require(cleared.session().version() == 6, "empty policy version 6");
            require(cleared.session().invariants().isEmpty(), "empty policy applied");
            require(cleared.changes().stream().allMatch(c -> InvariantChange.REMOVE
                    .equals(c.action())), "only REMOVE actions");
            require(!stale.guard("s1", "Давай PostgreSQL").blocked(),
                    "empty policy allows PostgreSQL");

            Files.deleteIfExists(sessionFile);
            InvariantService.ReloadResult missing = stale.reload("s1");
            require(missing.session().version() == 7, "missing file bumps version");
            require(missing.session().invariants().isEmpty(), "missing file means no rules");

            // 13. sessionId не должен выводить за пределы каталога сессий.
            Path outside = dir.resolve("evil.json");
            Files.writeString(outside, GLOBAL, StandardCharsets.UTF_8);
            expectInvalid(() -> stale.view("../evil"), "traversal view");
            expectInvalid(() -> stale.history("../evil", 10), "traversal history");
            expectInvalid(() -> stale.checks("../evil", 10), "traversal checks");
            expectInvalid(() -> stale.blockedCount("../evil"), "traversal checks count");
            expectInvalid(() -> stale.reload("../evil"), "traversal reload");

            // 14. Удаление чата чистит локальный файл и проверки.
            stale.onSessionDeleted("s1");
            require(!Files.exists(sessionFile), "session file deleted");
            require(stale.blockedCount("s1") == 0, "checks deleted");

            System.out.println("InvariantServiceSelfTest OK");
        } finally {
            deleteRecursively(dir);
        }
    }

    private static String sourceChangedDocument(int version) {
        String document = userRuleDocument(version, false);
        return document.replaceFirst("\"source\": \"system\"",
                "\"source\": \"user\"");
    }

    private static String userRuleDocument(int version, boolean withUserRule) {
        String budget = """
                {
                  "id": "base.pilot-budget",
                  "source": "system",
                  "title": "Бюджет пилота",
                  "category": "business",
                  "rule": "Бюджет пилота не более 300 000 рублей.",
                  "enforcement": "MAX_AMOUNT",
                  "maxAmount": 300000,
                  "contextTerms": ["бюджет"],
                  "active": true
                }""";
        String storage = """
                {
                  "id": "base.storage-sqlite",
                  "source": "system",
                  "title": "Хранилище: SQLite",
                  "category": "storage",
                  "rule": "SQLite или PostgreSQL.",
                  "enforcement": "FORBIDDEN_TERMS",
                  "terms": ["mysql"],
                  "active": true
                }""";
        String user = """
                {
                  "id": "chat.no-docker",
                  "source": "user",
                  "title": "Без Docker",
                  "category": "deployment",
                  "rule": "Docker в этом чате не используем.",
                  "enforcement": "FORBIDDEN_TERMS",
                  "terms": ["docker"],
                  "active": true
                }""";
        String invariants = withUserRule
                ? storage + ",\n" + budget + ",\n" + user
                : storage + ",\n" + budget;
        return """
                {
                  "version": %d,
                  "changeReason": "%s",
                  "invariants": [
                %s
                  ]
                }
                """.formatted(version,
                withUserRule ? "Добавляем локальное правило" : "Убираем локальное правило",
                invariants);
    }

    private static void expectInvalid(Runnable action, String label) {
        try {
            action.run();
            throw new AssertionError(label + ": ожидалась ошибка");
        } catch (InvariantService.InvariantException expected) {
            if (expected.getMessage() == null || expected.getMessage().isBlank()) {
                throw new AssertionError(label + ": пустая ошибка");
            }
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
