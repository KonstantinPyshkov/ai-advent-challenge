package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.TaskRejectedException;
import ru.pyshkov.huginn.agent.runtime.TaskService;
import ru.pyshkov.huginn.agent.store.SqliteTaskStore;
import ru.pyshkov.huginn.core.TaskStage;
import ru.pyshkov.huginn.core.TaskState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Проверяет, что состояние задачи лежит в SQLite и восстанавливается новым
 * экземпляром сервиса — то есть переживает перезапуск приложения.
 */
public final class TaskPersistenceSelfTest {

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("huginn-task-store-");
        Path db = dir.resolve("huginn.db");
        try {
            String id = "persisted-session";
            TaskService first = new TaskService(new SqliteTaskStore(db.toString()));
            first.setEnabled(id, true);
            first.mergeSurvey(id, Map.of(
                    TaskService.GOAL, "Цель",
                    TaskService.CONTEXT, "Контекст",
                    TaskService.CONSTRAINTS, "Ограничения",
                    TaskService.DONE_CRITERIA, "Критерии"));
            first.transition(id, TaskStage.PLANNING, false);
            first.savePlan(id, "план: проверить состояние");
            first.transition(id, TaskStage.EXECUTION, false);
            first.saveResult(id, "результат сохранён");
            first.pause(id);

            TaskService second = new TaskService(new SqliteTaskStore(db.toString()));
            TaskState restored = second.get(id);
            require(restored.stage() == TaskStage.EXECUTION, "stage survives restart");
            require(restored.paused(), "pause survives restart");
            require(restored.enabled(), "task mode survives restart");
            require("Цель".equals(restored.data().get(TaskService.GOAL)),
                    "survey answer survives restart");
            require("план: проверить состояние".equals(
                            restored.data().get(TaskService.PLAN)),
                    "approved plan survives restart");
            require("результат сохранён".equals(restored.data().get(TaskService.RESULT)),
                    "result survives restart");

            expectRejected(() -> second.transition(id, TaskStage.VALIDATION, false),
                    "paused restored task still rejects transitions");

            second.resume(id);
            TaskService third = new TaskService(new SqliteTaskStore(db.toString()));
            require(!third.get(id).paused(), "resume survives restart");
            require(third.get(id).stage() == TaskStage.EXECUTION,
                    "resume does not reset the stage");
            System.out.println("TaskPersistenceSelfTest OK");
        } finally {
            delete(dir);
        }
    }

    private static void expectRejected(Runnable action, String message) {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (TaskRejectedException expected) {
            // expected
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void delete(Path path) throws Exception {
        if (!Files.exists(path)) {
            return;
        }
        try (var stream = Files.walk(path)) {
            stream.sorted(java.util.Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (Exception ignored) {
                    // best effort for temp files
                }
            });
        }
    }
}
