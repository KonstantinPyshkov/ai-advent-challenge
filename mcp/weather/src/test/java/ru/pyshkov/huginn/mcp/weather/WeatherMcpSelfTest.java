package ru.pyshkov.huginn.mcp.weather;

import ru.pyshkov.huginn.mcp.McpConnection;
import ru.pyshkov.huginn.mcp.McpServerConfig;

import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Проверка сервера по настоящему MCP-протоколу: запуск stdio-процесса,
 * рукопожатие, tools/list и tools/call с ошибкой параметров. Сеть не нужна.
 */
public final class WeatherMcpSelfTest {

    public static void main(String[] args) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = Arrays.stream(System.getProperty("java.class.path")
                        .split(File.pathSeparator))
                .filter(entry -> !entry.isBlank())
                .map(entry -> Path.of(entry).toAbsolutePath().normalize().toString())
                .collect(Collectors.joining(File.pathSeparator));

        McpServerConfig config = new McpServerConfig(
                "weather", "stdio", null, java,
                List.of("-cp", classpath, WeatherServerMain.class.getName()),
                Map.of(), 20, "collision", List.of(), true);

        McpConnection connection = new McpConnection(config);
        try {
            connection.connect();
            require(connection.state() == McpConnection.State.CONNECTED,
                    "соединение: " + connection.error());
            require(!connection.protocolVersion().isBlank(),
                    "протокол не согласован");
            // Версию согласует SDK; проверяем формат, а не конкретную дату.
            require(connection.protocolVersion().matches("\\d{4}-\\d{2}-\\d{2}"),
                    "протокол: " + connection.protocolVersion());
            require(connection.tools().size() == 1,
                    "инструментов: " + connection.tools().size());
            require(WeatherTool.NAME.equals(connection.tools().get(0).name()),
                    "имя: " + connection.tools().get(0).name());
            require(connection.tools().get(0).inputSchema() != null,
                    "схема инструмента не пришла");

            Map<String, Object> info = connection.toolInfo().get(0);
            Map<?, ?> schema = (Map<?, ?>) info.get("parameters");
            require(schema != null && List.of("city").equals(schema.get("required")),
                    "required в схеме: " + schema);

            McpConnection.ToolCallOutcome empty = connection.call(
                    WeatherTool.NAME, Map.of("city", ""));
            require(empty.error(), "пустой город должен вернуть ошибку");
            require(empty.content().startsWith("Ошибка:"),
                    "текст ошибки: " + empty.content());

            McpConnection.ToolCallOutcome range = connection.call(
                    WeatherTool.NAME, Map.of("city", "Москва", "days", 0));
            require(range.error() && range.content().contains("от 1 до 7"),
                    "диапазон days: " + range.content());
        } finally {
            connection.close();
        }
        serverExitsOnEof(java, classpath);
        System.out.println("WeatherMcpSelfTest OK");
    }

    /** Сервер должен завершиться сам, когда клиент закрывает stdin. */
    private static void serverExitsOnEof(String java, String classpath) {
        Process process = null;
        try {
            process = new ProcessBuilder(java, "-cp", classpath,
                    WeatherServerMain.class.getName())
                    .redirectErrorStream(true)
                    .start();
            process.getOutputStream().close();
            boolean exited = process.waitFor(10, TimeUnit.SECONDS);
            require(exited, "сервер не завершился по EOF");
            require(process.exitValue() == 0, "код выхода сервера: " + process.exitValue());
        } catch (java.io.IOException | InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("запуск сервера для EOF: " + e.getMessage(), e);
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
