package ru.pyshkov.huginn.mcp;

import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
    private volatile Map<String, String> exposedNames = Map.of();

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
        Map<String, String> exposed = new HashMap<>();
        for (McpConnection connection : connections) {
            for (McpSchema.Tool tool : connection.tools()) {
                String exposedName = nameCounts.get(tool.name()) > 1
                        ? connection.config().name() + "__" + tool.name()
                        : tool.name();
                built.add(new McpTool(new McpToolAdapter(connection, exposedName, tool),
                        connection.config().name()));
                exposed.put(key(connection.config().name(), tool.name()), exposedName);
            }
        }
        tools = List.copyOf(built);
        exposedNames = Map.copyOf(exposed);
    }

    private static String key(String server, String tool) {
        return server + "\u0000" + tool;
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
                failed.add("MCP " + connection.config().name() + ": unavailable");
            }
        }
        return String.join("; ", failed);
    }

    public List<ServerStatus> statuses() {
        List<ServerStatus> result = new ArrayList<>();
        for (McpConnection connection : connections) {
            List<Map<String, Object>> toolInfo = new ArrayList<>();
            for (Map<String, Object> item : connection.toolInfo()) {
                Map<String, Object> copy = new LinkedHashMap<>(item);
                String original = String.valueOf(item.getOrDefault("name", ""));
                copy.put("exposedName", exposedNames.getOrDefault(
                        key(connection.config().name(), original), original));
                toolInfo.add(copy);
            }
            result.add(new ServerStatus(
                    connection.config().name(),
                    connection.config().runner(),
                    connection.state() == McpConnection.State.CONNECTED ? "connected" : "unavailable",
                    connection.protocolVersion(),
                    connection.tools().size(),
                    connection.reason(),
                    toolInfo));
        }
        return result;
    }

    /**
     * Системный блок для ответа на вопрос «что подключено»: число серверов и
     * методов, список серверов и вызовных имён. Плоский список tools не меняет.
     */
    public String catalogBlock() {
        if (connections.isEmpty()) {
            return "";
        }
        long connected = connections.stream()
                .filter(connection -> connection.state() == McpConnection.State.CONNECTED)
                .count();
        StringBuilder block = new StringBuilder("MCP-серверы: подключено ")
                .append(connected).append(" из ").append(connections.size())
                .append(", методов ").append(tools.size()).append(".\n");
        for (McpConnection connection : connections) {
            block.append("- ").append(connection.config().name()).append(": ");
            if (connection.state() != McpConnection.State.CONNECTED) {
                block.append("unavailable");
            } else {
                List<String> names = new ArrayList<>();
                for (McpTool tool : tools) {
                    if (tool.server().equals(connection.config().name())) {
                        names.add(tool.adapter().spec().name());
                    }
                }
                block.append(names.isEmpty() ? "нет методов" : String.join(", ", names));
            }
            block.append('\n');
        }
        return block.toString().strip();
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
        tools = List.of();
        exposedNames = Map.of();
    }
}
