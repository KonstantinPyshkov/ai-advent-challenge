package ru.pyshkov.huginn.web;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.runtime.TaskRejectedException;
import ru.pyshkov.huginn.agent.runtime.TaskService;
import ru.pyshkov.huginn.core.TaskStage;
import ru.pyshkov.huginn.core.TaskState;

import java.util.Map;

@RestController
@RequestMapping("/api/task")
public class TaskController {

    private final TaskService tasks;

    public TaskController(TaskService tasks) {
        this.tasks = tasks;
    }

    @GetMapping
    public TaskState get(@RequestParam String sessionId) {
        requireSession(sessionId);
        return tasks.get(sessionId);
    }

    @PostMapping("/mode")
    public TaskState mode(@RequestBody Mode request) {
        requireSession(request.sessionId());
        return tasks.setEnabled(request.sessionId(), request.enabled());
    }

    @PostMapping("/survey")
    public TaskState survey(@RequestBody Survey request) {
        requireSession(request.sessionId());
        return tasks.mergeSurvey(request.sessionId(), request.answers());
    }

    @PostMapping("/plan")
    public TaskState plan(@RequestBody Plan request) {
        requireSession(request.sessionId());
        return tasks.savePlan(request.sessionId(), request.plan());
    }

    @PostMapping("/result")
    public TaskState result(@RequestBody Result request) {
        requireSession(request.sessionId());
        return tasks.saveResult(request.sessionId(), request.result());
    }

    /**
     * Подтверждение перехода кнопкой в правой панели. Данные этапа уже
     * сохранены из чата; для DONE нажатие кнопки считается подтверждением.
     */
    @PostMapping("/confirm")
    public TaskState confirm(@RequestBody Session request) {
        requireSession(request.sessionId());
        return tasks.confirmNext(request.sessionId());
    }

    @PostMapping("/transition")
    public TaskState transition(@RequestBody Transition request) {
        requireSession(request.sessionId());
        TaskStage target;
        try {
            target = TaskStage.valueOf(request.target().toUpperCase());
        } catch (Exception e) {
            throw new InvalidRequest("Неизвестный этап: " + request.target());
        }
        return tasks.transition(request.sessionId(), target, request.confirmed());
    }

    @PostMapping("/pause")
    public TaskState pause(@RequestBody Session request) {
        requireSession(request.sessionId());
        return tasks.pause(request.sessionId());
    }

    @PostMapping("/resume")
    public TaskState resume(@RequestBody Session request) {
        requireSession(request.sessionId());
        return tasks.resume(request.sessionId());
    }

    private static void requireSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new InvalidRequest("Не указан sessionId");
        }
    }

    @ExceptionHandler(TaskRejectedException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> rejected(TaskRejectedException e) {
        return Map.of("error", e.getMessage());
    }

    @ExceptionHandler(InvalidRequest.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalid(InvalidRequest e) {
        return Map.of("error", e.getMessage());
    }

    public record Session(String sessionId) {
    }

    public record Mode(String sessionId, boolean enabled) {
    }

    public record Survey(String sessionId, Map<String, String> answers) {
    }

    public record Plan(String sessionId, String plan) {
    }

    public record Result(String sessionId, String result) {
    }

    public record Transition(String sessionId, String target, boolean confirmed) {
    }

    public static class InvalidRequest extends RuntimeException {
        public InvalidRequest(String message) {
            super(message);
        }
    }
}
