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

public final class TaskResultTool implements ToolPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final TaskService tasks;
    private final ToolSpec spec;

    public TaskResultTool(TaskService tasks) {
        this.tasks = tasks;
        ObjectNode parameters = JSON.createObjectNode();
        parameters.put("type", "object");
        ObjectNode properties = parameters.putObject("properties");
        properties.putObject("result").put("type", "string")
                .put("description", "Результат выполнения, полученный в чате");
        parameters.putArray("required").add("result");
        this.spec = new ToolSpec("task_result",
                "Сохраняет результат выполнения на этапе EXECUTION или повторно "
                        + "на VALIDATION. Не выдумывай результат.",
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
            TaskState state = tasks.saveResult(context.sessionId(),
                    arguments.path("result").asText(""));
            String validation = state.validationMessage().isBlank()
                    ? "" : " Проверка: " + state.validationMessage();
            return new ToolResult(null, spec.name(),
                    "Результат сохранён." + validation, false);
        } catch (IllegalArgumentException e) {
            return new ToolResult(null, spec.name(),
                    "Результат не сохранён: " + e.getMessage(), true);
        }
    }
}
