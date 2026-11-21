package ru.pyshkov.huginn.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.runtime.TaskService;
import ru.pyshkov.huginn.core.TaskStage;
import ru.pyshkov.huginn.core.TaskState;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.ToolSpec;

public final class TaskTransitionTool implements ToolPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final TaskService tasks;
    private final ToolSpec spec;

    public TaskTransitionTool(TaskService tasks) {
        this.tasks = tasks;
        ObjectNode parameters = JSON.createObjectNode();
        parameters.put("type", "object");
        ObjectNode properties = parameters.putObject("properties");
        properties.putObject("target").put("type", "string")
                .put("description", "PLANNING, EXECUTION, VALIDATION или DONE");
        properties.putObject("confirm").put("type", "boolean")
                .put("description", "true только для DONE после явного подтверждения пользователя");
        parameters.putArray("required").add("target");
        this.spec = new ToolSpec("task_transition",
                "Переводит задачу на следующий разрешённый этап. Вызывай только "
                        + "когда пользователь явно попросил перейти или подтвердил "
                        + "переход. Сервер сверяет последнее сообщение пользователя и "
                        + "проверяет переход до применения: перескок, отсутствие "
                        + "анкеты/плана/результата и завершение без проверки или "
                        + "подтверждения отклоняются.",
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
        String rawTarget = arguments.path("target").asText("").strip().toUpperCase();
        TaskStage target;
        try {
            target = TaskStage.valueOf(rawTarget);
        } catch (IllegalArgumentException e) {
            return new ToolResult(null, spec.name(),
                    "Переход отклонён: неизвестный этап «" + rawTarget
                            + "». Допустимы: PLANNING, EXECUTION, VALIDATION, DONE",
                    true);
        }
        try {
            TaskState state = tasks.transitionFromChat(context.sessionId(), target,
                    arguments.path("confirm").asBoolean(false), context.lastUserMessage());
            return new ToolResult(null, spec.name(),
                    state.stage() + " · " + state.step()
                            + " · ожидается: " + state.expectedAction(), false);
        } catch (IllegalArgumentException e) {
            return new ToolResult(null, spec.name(), "Переход отклонён: " + e.getMessage(), true);
        }
    }
}
