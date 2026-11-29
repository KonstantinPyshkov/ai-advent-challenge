package ru.pyshkov.huginn.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.spec.McpSchema;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Одно MCP-соединение: запуск, рукопожатие, список инструментов, вызовы. */
public final class McpConnection implements AutoCloseable {

    public enum State {
        CONNECTED, UNAVAILABLE
    }

    public record ToolCallOutcome(String content, boolean error) {
    }

    private final McpServerConfig config;
    private McpSyncClient client;
    private State state = State.UNAVAILABLE;
    private String protocolVersion = "";
    private String error = "";
    private String stderr = "";
    private List<McpSchema.Tool> tools = List.of();

    public McpConnection(McpServerConfig config) {
        this.config = config;
    }

    public McpServerConfig config() {
        return config;
    }

    public synchronized void connect() {
        closeClient();
        state = State.UNAVAILABLE;
        error = "";
        stderr = "";
        tools = List.of();
        try {
            Path workDir = Files.createTempDirectory("huginn-mcp-");
            HuginnStdioTransport transport = new HuginnStdioTransport(
                    parameters(), new JacksonMcpJsonMapper(), workDir);
            transport.setStdErrorHandler(line -> {
                if (line != null && !line.isBlank()) {
                    stderr = line.strip();
                }
            });
            client = McpClient.sync(transport)
                    .clientInfo(new McpSchema.Implementation("huginn", "1.0"))
                    .requestTimeout(Duration.ofSeconds(config.timeoutSeconds()))
                    .initializationTimeout(Duration.ofSeconds(config.timeoutSeconds()))
                    .jsonSchemaValidator(new NoopSchemaValidator())
                    .build();
            McpSchema.InitializeResult init = client.initialize();
            protocolVersion = init.protocolVersion();
            List<McpSchema.Tool> listed = client.listTools().tools();
            List<McpSchema.Tool> filtered = new ArrayList<>();
            for (McpSchema.Tool tool : listed) {
                if (!config.excludes(tool.name())) {
                    filtered.add(tool);
                }
            }
            tools = List.copyOf(filtered);
            state = State.CONNECTED;
        } catch (Throwable e) {
            state = State.UNAVAILABLE;
            error = describe(e);
            closeClient();
        }
    }

    private ServerParameters parameters() {
        if ("docker".equals(config.runner())) {
            List<String> args = new ArrayList<>(List.of(
                    "run", "-i", "--rm", "--init",
                    "--read-only", "--tmpfs", "/tmp",
                    "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
                    "--user", "10001:10001"));
            config.env().forEach((key, value) -> {
                args.add("-e");
                args.add(key + "=" + value);
            });
            for (String volume : config.volumes()) {
                args.add("-v");
                args.add(volume);
            }
            args.add(config.image());
            return ServerParameters.builder("docker").args(args).build();
        }
        return ServerParameters.builder(config.command()).args(config.args()).build();
    }

    public synchronized ToolCallOutcome call(String toolName, Map<String, Object> arguments) {
        if (state != State.CONNECTED || client == null) {
            return new ToolCallOutcome("MCP-сервер " + config.name()
                    + " недоступен: " + reason(), true);
        }
        try {
            McpSchema.CallToolResult result = client.callTool(
                    new McpSchema.CallToolRequest(toolName, arguments));
            StringBuilder text = new StringBuilder();
            for (McpSchema.Content content : result.content()) {
                String part = content instanceof McpSchema.TextContent textContent
                        ? textContent.text()
                        : content.toString();
                if (part != null && !part.isBlank()) {
                    if (!text.isEmpty()) {
                        text.append('\n');
                    }
                    text.append(part);
                }
            }
            return new ToolCallOutcome(text.isEmpty() ? "(пустой ответ)" : text.toString(),
                    Boolean.TRUE.equals(result.isError()));
        } catch (RuntimeException e) {
            return new ToolCallOutcome("Ошибка MCP: " + describe(e), true);
        }
    }

    public State state() {
        return state;
    }

    public String protocolVersion() {
        return protocolVersion;
    }

    public String error() {
        return error;
    }

    public String stderr() {
        return stderr;
    }

    public String reason() {
        if (!error.isBlank()) {
            return error;
        }
        return state == State.CONNECTED ? "" : "соединение не установлено";
    }

    public List<McpSchema.Tool> tools() {
        return state == State.CONNECTED ? tools : List.of();
    }

    /** Инструменты для UI: имя, описание, схема. */
    public List<Map<String, Object>> toolInfo() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (McpSchema.Tool tool : tools()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", tool.name());
            item.put("description", tool.description());
            item.put("parameters", tool.inputSchema() == null ? Map.of() : tool.inputSchema());
            result.add(item);
        }
        return result;
    }

    @Override
    public synchronized void close() {
        closeClient();
        state = State.UNAVAILABLE;
    }

    private void closeClient() {
        if (client != null) {
            try {
                client.close();
            } catch (RuntimeException ignored) {
                // соединение уже могло упасть
            }
            client = null;
        }
    }

    private static String describe(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getMessage() == null) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
    }
}
