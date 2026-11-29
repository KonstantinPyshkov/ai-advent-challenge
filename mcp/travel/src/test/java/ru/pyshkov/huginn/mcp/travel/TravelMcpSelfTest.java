package ru.pyshkov.huginn.mcp.travel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.mcp.McpConnection;
import ru.pyshkov.huginn.mcp.McpServerConfig;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Проверка сервера поездок по настоящему MCP-протоколу: stdio, 2 инструмента. */
public final class TravelMcpSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = Arrays.stream(System.getProperty("java.class.path")
                        .split(File.pathSeparator))
                .filter(entry -> !entry.isBlank())
                .map(entry -> Path.of(entry).toAbsolutePath().normalize().toString())
                .collect(Collectors.joining(File.pathSeparator));
        Path dir = Files.createTempDirectory("travel-mcp-test");
        String db = dir.resolve("travel.db").toString();

        McpServerConfig config = new McpServerConfig(
                "travel", "stdio", null, java,
                List.of("-Dhuginn.travel.db=" + db, "-Dhuginn.travel.variant=main",
                        "-cp", classpath, TravelServerMain.class.getName()),
                Map.of(), 20, "collision", List.of(), true);

        McpConnection connection = new McpConnection(config);
        try {
            connection.connect();
            require(connection.state() == McpConnection.State.CONNECTED,
                    "соединение: " + connection.error());
            require(connection.tools().size() == 2,
                    "инструментов: " + connection.tools().size());
            List<String> names = connection.tools().stream().map(tool -> tool.name()).toList();
            require(names.containsAll(List.of(TravelTools.ROUTE, TravelTools.PAST)),
                    "имена: " + names);

            McpConnection.ToolCallOutcome route = connection.call(TravelTools.ROUTE,
                    Map.of("from", "Саранск", "to", "Сочи"));
            require(!route.error(), "route: " + route.content());
            JsonNode routeNode = JSON.readTree(route.content());
            require(routeNode.path("distanceKm").asInt() == 1_540,
                    "distance: " + route.content());
            require(routeNode.path("durationHours").asInt() == 21,
                    "duration: " + route.content());

            McpConnection.ToolCallOutcome past = connection.call(TravelTools.PAST, Map.of());
            require(!past.error(), "past: " + past.content());
            JsonNode pastNode = JSON.readTree(past.content());
            require(pastNode.path("count").asInt() == 3, "count: " + past.content());
            require(pastNode.path("averageTotal").asInt() == 44_333,
                    "average: " + past.content());

            McpConnection.ToolCallOutcome bad = connection.call(TravelTools.ROUTE,
                    Map.of("from", "Казань", "to", "Сочи"));
            require(bad.error(), "неизвестный маршрут должен быть ошибкой");
        } finally {
            connection.close();
        }
        altRoute(java, classpath, db);
        exitsOnEof(java, classpath, db);
        System.out.println("TravelMcpSelfTest OK");
    }

    private static void altRoute(String java, String classpath, String db) {
        McpServerConfig config = new McpServerConfig(
                "travel-alt", "stdio", null, java,
                List.of("-Dhuginn.travel.db=" + db, "-Dhuginn.travel.variant=alt",
                        "-cp", classpath, TravelServerMain.class.getName()),
                Map.of(), 20, "collision", List.of(), true);
        McpConnection connection = new McpConnection(config);
        try {
            connection.connect();
            require(connection.state() == McpConnection.State.CONNECTED,
                    "alt-соединение: " + connection.error());
            McpConnection.ToolCallOutcome route = connection.call(TravelTools.ROUTE,
                    Map.of("from", "Саранск", "to", "Сочи"));
            require(!route.error(), "alt route: " + route.content());
            JsonNode node = JSON.readTree(route.content());
            require(node.path("distanceKm").asInt() == 1_560, "alt distance: " + route.content());
            require(node.path("durationHours").asInt() == 22, "alt duration: " + route.content());
        } catch (Exception error) {
            throw new AssertionError("alt-вариант: " + error.getMessage(), error);
        } finally {
            connection.close();
        }
    }

    private static void exitsOnEof(String java, String classpath, String db) throws Exception {
        Process process = null;
        try {
            process = new ProcessBuilder(java, "-Dhuginn.travel.db=" + db,
                    "-cp", classpath, TravelServerMain.class.getName())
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
