package ru.pyshkov.huginn.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.runtime.TaskService;
import ru.pyshkov.huginn.core.TaskState;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.ToolSpec;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Сохраняет ответы анкеты, которые пользователь написал в чате.
 * Незаполненные поля не выдумываются: их можно передать позже.
 */
public final class TaskSurveyTool implements ToolPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final TaskService tasks;
    private final ToolSpec spec;

    public TaskSurveyTool(TaskService tasks) {
        this.tasks = tasks;
        ObjectNode parameters = JSON.createObjectNode();
        parameters.put("type", "object");
        ObjectNode properties = parameters.putObject("properties");
        properties.putObject(TaskService.GOAL).put("type", "string")
                .put("description", "Цель задачи, явно названная пользователем");
        properties.putObject(TaskService.CONTEXT).put("type", "string")
                .put("description", "Контекст задачи");
        properties.putObject(TaskService.CONSTRAINTS).put("type", "string")
                .put("description", "Ограничения");
        properties.putObject(TaskService.DONE_CRITERIA).put("type", "string")
                .put("description", "Критерии готовности");
        this.spec = new ToolSpec("task_survey",
                "Сохраняет ответы анкеты в состоянии задачи. Передавай только те "
                        + "поля, которые пользователь явно назвал в чате. Не выдумывай "
                        + "ответы. Можно вызывать несколько раз по мере ответов.",
                parameters);
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        if (!tasks.isEnabled(context.sessionId())) {
            return new ToolResult(null, spec.name(), "Режим задачи выключен", true);
        }
        Map<String, String> answers = new LinkedHashMap<>();
        for (String field : new String[]{TaskService.GOAL, TaskService.CONTEXT,
                TaskService.CONSTRAINTS, TaskService.DONE_CRITERIA}) {
            String value = arguments.path(field).asText("").strip();
            if (!value.isEmpty()) {
                answers.put(field, value);
            }
        }
        if (answers.isEmpty()) {
            return new ToolResult(null, spec.name(),
                    "Не передано ни одного ответа анкеты", true);
        }
        try {
            TaskState state = tasks.mergeSurvey(context.sessionId(), answers);
            int filled = 0;
            for (String field : new String[]{TaskService.GOAL, TaskService.CONTEXT,
                    TaskService.CONSTRAINTS, TaskService.DONE_CRITERIA}) {
                String value = state.data().get(field);
                if (value != null && !value.isBlank()) {
                    filled++;
                }
            }
            return new ToolResult(null, spec.name(),
                    "Анкета сохранена: " + filled + " из 4 полей. "
                            + (filled == 4
                            ? "Можно подтвердить переход в PLANNING."
                            : "Запроси у пользователя оставшиеся ответы."), false);
        } catch (IllegalArgumentException e) {
            return new ToolResult(null, spec.name(),
                    "Анкета не сохранена: " + e.getMessage(), true);
        }
    }
}
