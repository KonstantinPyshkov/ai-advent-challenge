package ru.pyshkov.huginn.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.ToolSpec;

import java.util.LinkedHashMap;
import java.util.Map;

/** Инструмент MCP-сервера как обычный ToolPort. */
public final class McpToolAdapter implements ToolPort {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final McpConnection connection;
    private final String exposedName;
    private final String originalName;
    private final ToolSpec spec;

    public McpToolAdapter(McpConnection connection, String exposedName, McpSchema.Tool tool) {
        this.connection = connection;
        this.exposedName = exposedName;
        this.originalName = tool.name();
        JsonNode parameters = tool.inputSchema() == null
                ? emptySchema()
                : JSON.valueToTree(tool.inputSchema());
        this.spec = new ToolSpec(exposedName,
                tool.description() == null ? originalName : tool.description(),
                parameters);
    }

    private static JsonNode emptySchema() {
        var node = JSON.createObjectNode();
        node.put("type", "object");
        node.putObject("properties");
        return node;
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (arguments != null && arguments.isObject()) {
            arguments.fields().forEachRemaining(entry ->
                    args.put(entry.getKey(), JSON.convertValue(entry.getValue(), Object.class)));
        }
        McpConnection.ToolCallOutcome outcome = connection.call(originalName, args);
        return new ToolResult(null, exposedName, outcome.content(), outcome.error());
    }
}
