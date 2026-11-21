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

public final class TaskPauseTool implements ToolPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final TaskService tasks;
    private final ToolSpec spec;

    public TaskPauseTool(TaskService tasks) {
        this.tasks = tasks;
        ObjectNode parameters = JSON.createObjectNode();
        parameters.put("type", "object");
        ObjectNode properties = parameters.putObject("properties");
        properties.putObject("action").put("type", "string")
                .put("description", "pause или resume");
        parameters.putArray("required").add("action");
        this.spec = new ToolSpec("task_pause",
                "Ставит задачу на паузу или продолжает её. На паузе переходы запрещены.",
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
        String action = arguments.path("action").asText("").strip().toLowerCase();
        try {
            TaskState state;
            if ("pause".equals(action)) {
                state = tasks.pause(context.sessionId());
            } else if ("resume".equals(action)) {
                state = tasks.resume(context.sessionId());
            } else {
                return new ToolResult(null, spec.name(),
                        "Неизвестное действие: " + action + ". Допустимы: pause, resume", true);
            }
            return new ToolResult(null, spec.name(),
                    state.paused() ? "Задача на паузе" : "Задача продолжена: этап "
                            + state.stage(), false);
        } catch (IllegalArgumentException e) {
            return new ToolResult(null, spec.name(),
                    "Пауза не изменена: " + e.getMessage(), true);
        }
    }
}
