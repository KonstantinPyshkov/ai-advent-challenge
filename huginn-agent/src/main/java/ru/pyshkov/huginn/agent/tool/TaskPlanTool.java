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

public final class TaskPlanTool implements ToolPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final TaskService tasks;
    private final ToolSpec spec;

    public TaskPlanTool(TaskService tasks) {
        this.tasks = tasks;
        ObjectNode parameters = JSON.createObjectNode();
        parameters.put("type", "object");
        ObjectNode properties = parameters.putObject("properties");
        properties.putObject("plan").put("type", "string")
                .put("description", "План выполнения, сформулированный пользователем");
        parameters.putArray("required").add("plan");
        this.spec = new ToolSpec("task_plan",
                "Сохраняет утверждённый план на этапе PLANNING. Используй текст "
                        + "пользователя, не придумывай план сам.",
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
        try {
            TaskState state = tasks.savePlan(context.sessionId(),
                    arguments.path("plan").asText(""));
            return new ToolResult(null, spec.name(),
                    "План сохранён. Следующий этап: " + state.stage().next()
                            + ". Подтверди переход после явной просьбы пользователя.",
                    false);
        } catch (IllegalArgumentException e) {
            return new ToolResult(null, spec.name(),
                    "План не сохранён: " + e.getMessage(), true);
        }
    }
}
