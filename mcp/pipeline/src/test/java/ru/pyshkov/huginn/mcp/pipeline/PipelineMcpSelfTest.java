package ru.pyshkov.huginn.mcp.pipeline;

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

/** Проверка сервера по настоящему MCP-протоколу: stdio, три шага, файл. */
public final class PipelineMcpSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = Arrays.stream(System.getProperty("java.class.path")
                        .split(File.pathSeparator))
                .filter(entry -> !entry.isBlank())
                .map(entry -> Path.of(entry).toAbsolutePath().normalize().toString())
                .collect(Collectors.joining(File.pathSeparator));
        Path dir = Files.createTempDirectory("pipeline-mcp-test");
        String db = dir.resolve("pipeline.db").toString();
        String out = dir.resolve("out").toString();

        McpServerConfig config = new McpServerConfig(
                "pipeline", "stdio", null, java,
                List.of("-Dhuginn.pipeline.db=" + db, "-Dhuginn.pipeline.out=" + out,
                        "-cp", classpath, PipelineServerMain.class.getName()),
                Map.of(), 20, "collision", List.of(), true);

        McpConnection connection = new McpConnection(config);
        try {
            connection.connect();
            require(connection.state() == McpConnection.State.CONNECTED,
                    "соединение: " + connection.error());
            require(connection.tools().size() == 3,
                    "инструментов: " + connection.tools().size());
            List<String> names = connection.tools().stream().map(tool -> tool.name()).toList();
            require(names.containsAll(List.of(PipelineTools.SEARCH, PipelineTools.SUMMARIZE,
                    PipelineTools.SAVE)), "имена: " + names);

            McpConnection.ToolCallOutcome search = connection.call(PipelineTools.SEARCH,
                    Map.of("process", "doc-brief", "topic", "протокол MCP"));
            require(!search.error(), "search: " + search.content());
            JsonNode searchNode = JSON.readTree(search.content());
            require("OK".equals(searchNode.path("status").asText()), "search статус");

            McpConnection.ToolCallOutcome summarize = connection.call(PipelineTools.SUMMARIZE,
                    Map.of("parentStepId", searchNode.path("stepId").asText()));
            require(!summarize.error(), "summarize: " + summarize.content());
            JsonNode sumNode = JSON.readTree(summarize.content());
            require("OK".equals(sumNode.path("status").asText()), "summarize статус");

            McpConnection.ToolCallOutcome save = connection.call(PipelineTools.SAVE,
                    Map.of("parentStepId", sumNode.path("stepId").asText()));
            require(!save.error(), "save: " + save.content());
            JsonNode saveNode = JSON.readTree(save.content());
            require(Files.exists(Path.of(saveNode.path("data").path("file").asText())),
                    "файл не создан");

            McpConnection.ToolCallOutcome broken = connection.call(PipelineTools.SUMMARIZE,
                    Map.of("parentStepId", "нет-такого-шага"));
            require(broken.error(), "summarize без родителя должен быть ошибкой");
        } finally {
            connection.close();
        }
        exitsOnEof(java, classpath, db, out);
        System.out.println("PipelineMcpSelfTest OK");
    }

    private static void exitsOnEof(String java, String classpath, String db, String out)
            throws Exception {
        Process process = null;
        try {
            process = new ProcessBuilder(java,
                    "-Dhuginn.pipeline.db=" + db, "-Dhuginn.pipeline.out=" + out,
                    "-cp", classpath, PipelineServerMain.class.getName())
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
