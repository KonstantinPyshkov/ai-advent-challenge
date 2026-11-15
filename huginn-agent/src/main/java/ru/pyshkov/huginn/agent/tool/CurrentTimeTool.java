package ru.pyshkov.huginn.agent.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.ToolSpec;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

public final class CurrentTimeTool implements ToolPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss (XXX)");

    private final ToolSpec spec;

    public CurrentTimeTool() {
        ObjectNode parameters = JSON.createObjectNode();
        parameters.put("type", "object");
        parameters.putObject("properties");
        parameters.putArray("required");
        this.spec = new ToolSpec(
                "current_time",
                "Возвращает текущие локальные дату и время",
                parameters
        );
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public ToolResult execute(com.fasterxml.jackson.databind.JsonNode arguments, ToolContext context) {
        ZonedDateTime now = ZonedDateTime.now(context.clock());
        String zone = now.getZone().getId();
        return new ToolResult(null, spec.name(),
                now.format(FORMAT) + " " + zone, false);
    }
}
