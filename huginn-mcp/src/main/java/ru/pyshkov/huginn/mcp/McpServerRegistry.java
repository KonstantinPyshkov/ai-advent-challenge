package ru.pyshkov.huginn.mcp;

import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Все MCP-серверы: соединения, инструменты, статусы, переподключение. */
public final class McpServerRegistry implements AutoCloseable {

    public record McpTool(McpToolAdapter adapter, String server) {
    }

    public record ServerStatus(
            String name,
            String runner,
            String state,
            String protocolVersion,
            int toolCount,
            String error,
            List<Map<String, Object>> tools
    ) {
    }

    private final List<McpConnection> connections = new ArrayList<>();
    private volatile List<McpTool> tools = List.of();

    public McpServerRegistry(List<McpServerConfig> configs) {
        if (configs != null) {
            configs.stream()
                    .filter(McpServerConfig::enabled)
                    .forEach(config -> connections.add(new McpConnection(config)));
        }
    }

    /** Поднимает соединения при старте приложения. */
    public void startAll() {
        connections.forEach(McpConnection::connect);
        rebuildTools();
    }

    private synchronized void rebuildTools() {
        Map<String, Integer> nameCounts = new HashMap<>();
        for (McpConnection connection : connections) {
            for (McpSchema.Tool tool : connection.tools()) {
                nameCounts.merge(tool.name(), 1, Integer::sum);
            }
        }
        List<McpTool> built = new ArrayList<>();
        for (McpConnection connection : connections) {
            for (McpSchema.Tool tool : connection.tools()) {
                String exposed = nameCounts.get(tool.name()) > 1
                        ? connection.config().name() + "__" + tool.name()
                        : tool.name();
                built.add(new McpTool(new McpToolAdapter(connection, exposed, tool),
                        connection.config().name()));
            }
        }
        tools = List.copyOf(built);
    }

    public List<McpTool> tools() {
        return tools;
    }

    /**
     * Строка о недоступных серверах для системного контекста. Пустая, если
     * все соединения живы.
     */
    public String statusBlock() {
        List<String> failed = new ArrayList<>();
        for (McpConnection connection : connections) {
            if (connection.state() != McpConnection.State.CONNECTED) {
                failed.add("MCP " + connection.config().name() + ": unavailable ("
                        + connection.reason() + ")");
            }
        }
        return String.join("; ", failed);
    }

    public List<ServerStatus> statuses() {
        List<ServerStatus> result = new ArrayList<>();
        for (McpConnection connection : connections) {
            result.add(new ServerStatus(
                    connection.config().name(),
                    connection.config().runner(),
                    connection.state() == McpConnection.State.CONNECTED ? "connected" : "unavailable",
                    connection.protocolVersion(),
                    connection.tools().size(),
                    connection.reason(),
                    connection.toolInfo()));
        }
        return result;
    }

    public boolean reconnect(String name) {
        for (McpConnection connection : connections) {
            if (connection.config().name().equals(name)) {
                connection.connect();
                rebuildTools();
                return connection.state() == McpConnection.State.CONNECTED;
            }
        }
        return false;
    }

    public boolean hasServer(String name) {
        return connections.stream().anyMatch(c -> c.config().name().equals(name));
    }

    @Override
    public void close() {
        connections.forEach(McpConnection::close);
    }
}
