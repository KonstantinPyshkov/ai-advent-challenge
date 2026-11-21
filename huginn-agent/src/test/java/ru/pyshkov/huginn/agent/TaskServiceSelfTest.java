package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.TaskService;
import ru.pyshkov.huginn.core.TaskStage;
import ru.pyshkov.huginn.core.TaskState;

import java.util.Map;

public final class TaskServiceSelfTest {

    private static final Map<String, String> SURVEY = Map.of(
            TaskService.GOAL, "Проверить FSM",
            TaskService.CONTEXT, "День 13",
            TaskService.CONSTRAINTS, "Без git",
            TaskService.DONE_CRITERIA, "Тесты и UI-прогон");

    public static void main(String[] args) {
        surveyFlow();
        confirmNextFlow();
        modeIsolation();
        System.out.println("TaskServiceSelfTest OK");
    }

    private static void surveyFlow() {
        TaskService tasks = new TaskService();
        String id = "s1";
        TaskState initial = tasks.get(id);
        require(initial.stage() == TaskStage.INTAKE, "initial intake");
        require("Заполнить анкету".equals(initial.step()), "initial step");
        require(!initial.enabled(), "mode is off by default");

        tasks.setEnabled(id, true);
        require(tasks.isEnabled(id), "mode enabled and persisted");

        expectRejected(() -> tasks.transition(id, TaskStage.EXECUTION, false),
                "intake -> execution must be rejected");
        expectRejected(() -> tasks.transition(id, TaskStage.VALIDATION, false),
                "intake -> validation must be rejected");
        require(tasks.get(id).stage() == TaskStage.INTAKE, "state unchanged after reject");

        expectRejected(() -> tasks.transition(id, TaskStage.PLANNING, false),
                "planning without survey must be rejected");

        tasks.pause(id);
        expectRejected(() -> tasks.mergeSurvey(id, SURVEY),
                "survey cannot be changed while paused");
        tasks.resume(id);

        TaskState partial = tasks.mergeSurvey(id, Map.of(TaskService.GOAL, "Цель"));
        require("Цель".equals(partial.data().get(TaskService.GOAL)), "partial survey saved");
        require(partial.data().get(TaskService.CONTEXT) == null, "missing field stays empty");
        require(partial.stage() == TaskStage.INTAKE, "partial survey keeps intake");

        expectRejected(() -> tasks.transition(id, TaskStage.PLANNING, false),
                "incomplete survey must block planning");

        TaskState complete = tasks.mergeSurvey(id, Map.of(
                TaskService.CONTEXT, SURVEY.get(TaskService.CONTEXT),
                TaskService.CONSTRAINTS, SURVEY.get(TaskService.CONSTRAINTS),
                TaskService.DONE_CRITERIA, SURVEY.get(TaskService.DONE_CRITERIA)));
        require(complete.expectedAction().contains("подтвердить"),
                "complete survey suggests confirmation");

        TaskState planning = tasks.transition(id, TaskStage.PLANNING, false);
        require(planning.stage() == TaskStage.PLANNING, "survey -> planning");
        require("Согласовать план".equals(planning.step()), "planning step");
        require(planning.data().get(TaskService.PLAN) == null, "plan is not set yet");

        expectRejected(() -> tasks.transition(id, TaskStage.EXECUTION, false),
                "execution without plan must be rejected");
        tasks.savePlan(id, "план: проверить FSM");
        TaskState execution = tasks.transition(id, TaskStage.EXECUTION, false);
        require(execution.stage() == TaskStage.EXECUTION, "planning -> execution");
        require("план: проверить FSM".equals(execution.data().get(TaskService.PLAN)),
                "approved plan stored");

        tasks.pause(id);
        expectRejected(() -> tasks.transition(id, TaskStage.VALIDATION, false),
                "paused transition must be rejected");
        TaskState resumed = tasks.resume(id);
        require(resumed.stage() == TaskStage.EXECUTION, "resume keeps stage");
        require("план: проверить FSM".equals(resumed.data().get(TaskService.PLAN)),
                "resume keeps plan");

        expectRejected(() -> tasks.transition(id, TaskStage.VALIDATION, false),
                "validation without result must be rejected");
        tasks.saveResult(id, "результат проверен");
        TaskState validation = tasks.transition(id, TaskStage.VALIDATION, false);
        require(validation.stage() == TaskStage.VALIDATION, "execution -> validation");
        require(validation.validationPassed(), "survey validation passed");

        expectRejected(() -> tasks.transition(id, TaskStage.DONE, false),
                "done without confirmation must be rejected");
        TaskState done = tasks.transition(id, TaskStage.DONE, true);
        require(done.stage() == TaskStage.DONE, "done after validation and confirmation");
        require(done.validationPassed(), "validation result survives DONE");
        require("Действий не требуется".equals(done.expectedAction()),
                "done has no expected action");
    }

    private static void confirmNextFlow() {
        TaskService tasks = new TaskService();
        String id = "s2";
        tasks.setEnabled(id, true);
        tasks.mergeSurvey(id, SURVEY);
        require(tasks.confirmNext(id).stage() == TaskStage.PLANNING, "panel confirms planning");
        tasks.savePlan(id, "план из чата");
        require(tasks.confirmNext(id).stage() == TaskStage.EXECUTION, "panel confirms execution");
        tasks.saveResult(id, "результат из чата");
        TaskState validation = tasks.confirmNext(id);
        require(validation.stage() == TaskStage.VALIDATION, "panel confirms validation");
        require(validation.validationPassed(), "panel validation passed");
        TaskState done = tasks.confirmNext(id);
        require(done.stage() == TaskStage.DONE, "panel confirmation completes DONE");
        expectRejected(() -> tasks.confirmNext(id), "completed task has no next stage");
    }

    private static void modeIsolation() {
        TaskService tasks = new TaskService();
        String id = "s3";
        require(!tasks.isEnabled(id), "unknown session is disabled");
        require(tasks.get(id) != null, "state can be read while mode is off");
        require(!tasks.isEnabled(id), "reading state does not enable the mode");
        expectRejected(() -> tasks.get(" "), "blank session id is rejected");
    }

    private static void expectRejected(Runnable action, String message) {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IllegalArgumentException expected) {
            // expected: the FSM rejected the operation before applying it
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
