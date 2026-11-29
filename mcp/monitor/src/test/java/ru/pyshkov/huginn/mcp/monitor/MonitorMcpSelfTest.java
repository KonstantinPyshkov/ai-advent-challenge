package ru.pyshkov.huginn.mcp.monitor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.mcp.McpConnection;
import ru.pyshkov.huginn.mcp.McpServerConfig;

import java.io.File;
import java.nio.file.Files;
import java.time.Instant;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Проверка сервера по настоящему MCP-протоколу: stdio, 3 инструмента, save/read. */
public final class MonitorMcpSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = Arrays.stream(System.getProperty("java.class.path")
                        .split(File.pathSeparator))
                .filter(entry -> !entry.isBlank())
                .map(entry -> Path.of(entry).toAbsolutePath().normalize().toString())
                .collect(Collectors.joining(File.pathSeparator));
        Path dir = Files.createTempDirectory("monitor-mcp-test");
        String db = dir.resolve("monitor.db").toString();

        McpServerConfig config = new McpServerConfig(
                "monitor", "stdio", null, java,
                List.of("-Dhuginn.monitor.db=" + db, "-cp", classpath,
                        MonitorServerMain.class.getName()),
                Map.of(), 20, "collision", List.of(), true);

        McpConnection connection = new McpConnection(config);
        try {
            connection.connect();
            require(connection.state() == McpConnection.State.CONNECTED,
                    "соединение: " + connection.error());
            require(connection.tools().size() == 3,
                    "инструментов: " + connection.tools().size());
            List<String> names = connection.tools().stream().map(tool -> tool.name()).toList();
            require(names.containsAll(List.of(MonitorTools.COLLECT, MonitorTools.SAVE,
                    MonitorTools.READ)), "имена: " + names);

            Map<String, Object> quote = new LinkedHashMap<>();
            quote.put("pair", "ETHUSD");
            quote.put("last", "100.10");
            quote.put("volume24h", "1000.0");
            quote.put("trades24h", 5);
            quote.put("retrievedAt", Instant.now().toString());
            McpConnection.ToolCallOutcome saved = connection.call(MonitorTools.SAVE,
                    Map.of("scheduleId", "task-1", "quote", quote));
            require(!saved.error(), "save: " + saved.content());
            require(JSON.readTree(saved.content()).path("total").asInt() == 1,
                    "total: " + saved.content());

            McpConnection.ToolCallOutcome read = connection.call(MonitorTools.READ,
                    Map.of("scheduleId", "task-1"));
            require(!read.error(), "read: " + read.content());
            JsonNode summary = JSON.readTree(read.content());
            require(summary.path("count").asInt() == 1, "count: " + read.content());
            require("100.10".equals(summary.path("last").path("last").asText()),
                    "last: " + read.content());

            McpConnection.ToolCallOutcome bad = connection.call(MonitorTools.READ, Map.of());
            require(bad.error(), "без scheduleId должна быть ошибка");
        } finally {
            connection.close();
        }
        exitsOnEof(java, classpath, db);
        System.out.println("MonitorMcpSelfTest OK");
    }

    private static void exitsOnEof(String java, String classpath, String db) throws Exception {
        Process process = null;
        try {
            process = new ProcessBuilder(java, "-Dhuginn.monitor.db=" + db,
                    "-cp", classpath, MonitorServerMain.class.getName())
                    .redirectErrorStream(true)
                    .start();
            process.getOutputStream().close();
            boolean exited = process.waitFor(10, TimeUnit.SECONDS);
            require(exited, "сервер не завершился по EOF");
            require(process.exitValue() == 0, "код выхода: " + process.exitValue());
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
