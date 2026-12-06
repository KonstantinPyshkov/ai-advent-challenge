package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.runtime.MemoryPolicy;
import ru.pyshkov.huginn.agent.runtime.MemoryRule;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.agent.store.SqliteMemoryStore;
import ru.pyshkov.huginn.core.MemoryKind;
import ru.pyshkov.huginn.core.MemoryLayer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Самотест {@link TaskMemoryAnswer}: полный, частичный и пустой набор памяти. */
public final class TaskMemoryAnswerSelfTest {

    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("huginn-task-memory-", ".db");
        try {
            MemoryService memory = new MemoryService(
                    new SqliteMemoryStore(db.toString()), policy(), Clock.systemDefaultZone());
            TaskMemoryAnswer answer = new TaskMemoryAnswer(memory);

            fullSet(memory, answer);
            partialSet(memory, answer);
            emptyMemory(answer);
            System.out.println("TaskMemoryAnswerSelfTest OK");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static void fullSet(MemoryService memory, TaskMemoryAnswer answer) {
        memory.applyExtracted("s1", Map.of(
                "цель", List.of("Собрать отчёт по походу"),
                "ограничение", List.of("до 12 человек", "без автомобиля"),
                "уточнено", List.of("ночёвка в палатках")), Instant.now(), null);

        TaskMemoryAnswer.Answer full = answer.build("s1");
        require(full.text().equals("Цель: Собрать отчёт по походу\n"
                        + "Ограничения: до 12 человек; без автомобиля\n"
                        + "Уточнено: ночёвка в палатках"),
                "текст: " + full.text());
        require(full.sources().size() == 3, "источников: " + full.sources().size());
        checkSource(full.sources().get(0), -1, "цель");
        checkSource(full.sources().get(1), -2, "ограничение");
        checkSource(full.sources().get(2), -3, "уточнено");
        memory.clear(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE);
    }

    private static void partialSet(MemoryService memory, TaskMemoryAnswer answer) {
        memory.applyExtracted("s2", Map.of(
                "цель", List.of("Проверить адаптер"),
                "уточнено", List.of("стриминг включён")), Instant.now(), null);

        TaskMemoryAnswer.Answer partial = answer.build("s2");
        require(partial.text().equals("Цель: Проверить адаптер\n"
                        + "Уточнено: стриминг включён"),
                "частичный текст: " + partial.text());
        require(partial.sources().size() == 2, "источников: " + partial.sources().size());
        checkSource(partial.sources().get(0), -1, "цель");
        checkSource(partial.sources().get(1), -2, "уточнено");
        memory.clear(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE);
    }

    private static void emptyMemory(TaskMemoryAnswer answer) {
        TaskMemoryAnswer.Answer empty = answer.build("empty");
        require(empty.text().isEmpty(), "текст не пуст: " + empty.text());
        require(empty.sources().isEmpty(), "источники не пусты: " + empty.sources().size());
    }

    private static void checkSource(RagSource source, int index, String key) {
        require(source.index() == index, "index=" + source.index());
        require("память задачи".equals(source.source()), "source=" + source.source());
        require(key.equals(source.section()), "section=" + source.section());
        require(source.chunkId().isEmpty(), "chunkId=" + source.chunkId());
        require(source.score() == 0.0, "score=" + source.score());
        require(RagSource.ORIGIN_MEMORY.equals(source.origin()), "origin=" + source.origin());
    }

    private static MemoryPolicy policy() {
        return new MemoryPolicy(1, "test", MemoryKind.SINGLE, List.of(
                new MemoryRule("цель", "Цель", MemoryKind.SINGLE, List.of()),
                new MemoryRule("ограничение", "Ограничение", MemoryKind.LIST,
                        List.of("ограничения")),
                new MemoryRule("уточнено", "Уточнено", MemoryKind.LIST,
                        List.of("уточнение", "уточнения"))));
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
