package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.MemoryPolicy;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.agent.runtime.TaskLifecycleListener;
import ru.pyshkov.huginn.agent.runtime.TaskService;
import ru.pyshkov.huginn.agent.store.InMemoryTaskStore;
import ru.pyshkov.huginn.agent.store.SqliteMemoryStore;
import ru.pyshkov.huginn.core.MemoryAction;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.TaskStage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

public final class TaskMemoryCleanupSelfTest {

    private static final Map<String, String> SURVEY = Map.of(
            TaskService.GOAL, "Проверить очистку памяти",
            TaskService.CONTEXT, "День 15",
            TaskService.CONSTRAINTS, "Без git",
            TaskService.DONE_CRITERIA, "Working пуст, long-term сохранён");

    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("huginn-task-memory-", ".db");
        try {
            SqliteMemoryStore store = new SqliteMemoryStore(db.toString());
            MemoryService memory = new MemoryService(store, MemoryPolicy.defaults(),
                    Clock.fixed(Instant.parse("2026-11-21T12:00:00Z"), ZoneOffset.UTC));
            TaskService tasks = new TaskService(new InMemoryTaskStore(),
                    new TaskLifecycleListener() {
                        @Override
                        public void started(String sessionId) {
                            memory.taskStarted(sessionId);
                        }

                        @Override
                        public void completed(String sessionId) {
                            memory.taskCompleted(sessionId);
                        }
                    });

            memory.putManual("s1", "срок", "15 декабря", "manual",
                    MemoryLayer.LONG_TERM, null);
            completeByButton(tasks, "s1");
            require(store.list(MemoryLayer.WORKING, "s1").isEmpty(), "working cleared");
            require(store.find(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE, "срок")
                    .isPresent(), "long-term kept");
            require(memory.changes("s1", 100).stream()
                            .anyMatch(change -> change.action() == MemoryAction.CLEAR_WORKING),
                    "cleanup logged");

            tasks.setEnabled("s1", false);
            tasks.setEnabled("s1", true);
            require(tasks.get("s1").stage() == TaskStage.INTAKE,
                    "re-enable after DONE resets task");
            require(store.find(MemoryLayer.WORKING, "s1", "задача").isPresent(),
                    "re-enabled task gets working fact");

            completeByChat(tasks, "s2");
            require(store.list(MemoryLayer.WORKING, "s2").isEmpty(),
                    "chat path clears working");
            require(store.find(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE, "срок")
                    .isPresent(), "long-term kept after chat path");

            System.out.println("TaskMemoryCleanupSelfTest OK");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static void completeByButton(TaskService tasks, String id) {
        start(tasks, id);
        tasks.transition(id, TaskStage.VALIDATION);
        tasks.confirmNext(id);
        require(tasks.get(id).stage() == TaskStage.DONE, "button path done");
    }

    private static void completeByChat(TaskService tasks, String id) {
        start(tasks, id);
        tasks.transition(id, TaskStage.VALIDATION);
        tasks.transitionFromChat(id, TaskStage.DONE, true, "подтверждаю завершение");
        require(tasks.get(id).stage() == TaskStage.DONE, "chat path done");
    }

    private static void start(TaskService tasks, String id) {
        tasks.setEnabled(id, true);
        tasks.mergeSurvey(id, SURVEY);
        tasks.transition(id, TaskStage.PLANNING);
        tasks.savePlan(id, "План: проверить память");
        tasks.transition(id, TaskStage.EXECUTION);
        tasks.saveResult(id, "Результат: память проверена");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
