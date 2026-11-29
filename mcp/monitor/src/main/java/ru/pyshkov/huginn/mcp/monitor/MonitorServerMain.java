package ru.pyshkov.huginn.mcp.monitor;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import ru.pyshkov.huginn.mcp.JacksonMcpJsonMapper;
import ru.pyshkov.huginn.mcp.NoopSchemaValidator;

import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.function.Function;

/**
 * Точка входа MCP-сервера монитора: три инструмента, stdio, завершение по EOF.
 * БД накопленных замеров лежит на named volume {@code /data}.
 */
public final class MonitorServerMain {

    private MonitorServerMain() {
    }

    public static void main(String[] args) throws Exception {
        String dbPath = System.getProperty("huginn.monitor.db",
                System.getenv().getOrDefault("HUGINN_MONITOR_DB", "/data/monitor.db"));
        MonitorTools tools = new MonitorTools(new KrakenClient(), new QuoteStore(dbPath));

        CountDownLatch closed = new CountDownLatch(1);
        InputStream stdin = new EofAwareInputStream(System.in, closed);
        JacksonMcpJsonMapper mapper = new JacksonMcpJsonMapper();
        StdioServerTransportProvider transport = new StdioServerTransportProvider(
                mapper, stdin, System.out);

        McpServerFeatures.SyncToolSpecification collect =
                spec(MonitorSchemas.collect(), tools::collect);
        McpServerFeatures.SyncToolSpecification save =
                spec(MonitorSchemas.save(), tools::save);
        McpServerFeatures.SyncToolSpecification read =
                spec(MonitorSchemas.read(), tools::readPeriod);

        McpSyncServer server = McpServer.sync(transport)
                .jsonMapper(mapper)
                .serverInfo("huginn-monitor", "0.1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .validateToolInputs(false)
                .jsonSchemaValidator(new NoopSchemaValidator())
                .tools(collect, save, read)
                .build();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.closeGracefully();
            } catch (RuntimeException ignored) {
                // процесс уже завершается
            }
        }, "monitor-shutdown"));

        closed.await();
        server.closeGracefully();
    }

    private static McpServerFeatures.SyncToolSpecification spec(
            McpSchema.Tool tool, Function<java.util.Map<String, Object>, MonitorCallResult> call) {
        return new McpServerFeatures.SyncToolSpecification(tool, (exchange, request) -> {
            MonitorCallResult result = call.apply(request.arguments());
            return McpSchema.CallToolResult.builder()
                    .addTextContent(result.text())
                    .isError(result.error())
                    .build();
        });
    }
}
