package ru.pyshkov.huginn.mcp.weather;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import ru.pyshkov.huginn.mcp.JacksonMcpJsonMapper;
import ru.pyshkov.huginn.mcp.NoopSchemaValidator;

import java.io.InputStream;
import java.util.concurrent.CountDownLatch;

/**
 * Точка входа MCP-сервера: регистрирует {@code weather_forecast}, работает по
 * stdio и завершается по EOF или сигналу остановки.
 */
public final class WeatherServerMain {

    private WeatherServerMain() {
    }

    public static void main(String[] args) throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        InputStream stdin = new EofAwareInputStream(System.in, closed);
        JacksonMcpJsonMapper mapper = new JacksonMcpJsonMapper();
        StdioServerTransportProvider transport = new StdioServerTransportProvider(
                mapper, stdin, System.out);

        WeatherTool tool = new WeatherTool(new OpenMeteoClient());
        McpServerFeatures.SyncToolSpecification specification =
                new McpServerFeatures.SyncToolSpecification(
                        WeatherSchemas.weatherForecast(),
                        (exchange, request) -> {
                            WeatherCallResult result = tool.call(request.arguments());
                            return McpSchema.CallToolResult.builder()
                                    .addTextContent(result.text())
                                    .isError(result.error())
                                    .build();
                        });

        McpSyncServer server = McpServer.sync(transport)
                .jsonMapper(mapper)
                .serverInfo("huginn-weather", "0.1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .validateToolInputs(false)
                .jsonSchemaValidator(new NoopSchemaValidator())
                .tools(specification)
                .build();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.closeGracefully();
            } catch (RuntimeException ignored) {
                // процесс уже завершается
            }
        }, "weather-shutdown"));

        closed.await();
        server.closeGracefully();
    }
}
