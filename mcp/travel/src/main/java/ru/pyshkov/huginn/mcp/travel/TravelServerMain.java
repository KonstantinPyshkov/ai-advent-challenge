package ru.pyshkov.huginn.mcp.travel;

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
 * Точка входа MCP-сервера поездок: два инструмента, stdio, завершение по EOF.
 * История поездок лежит в SQLite на named volume {@code /data}.
 */
public final class TravelServerMain {

    private TravelServerMain() {
    }

    public static void main(String[] args) throws Exception {
        String dbPath = System.getProperty("huginn.travel.db",
                System.getenv().getOrDefault("HUGINN_TRAVEL_DB", "/data/travel.db"));
        String variant = System.getProperty("huginn.travel.variant",
                System.getenv().getOrDefault("HUGINN_TRAVEL_VARIANT", RouteCatalog.MAIN));
        TravelTools tools = new TravelTools(new RouteCatalog(variant), new TripStore(dbPath));

        CountDownLatch closed = new CountDownLatch(1);
        InputStream stdin = new EofAwareInputStream(System.in, closed);
        JacksonMcpJsonMapper mapper = new JacksonMcpJsonMapper();
        StdioServerTransportProvider transport = new StdioServerTransportProvider(
                mapper, stdin, System.out);

        McpServerFeatures.SyncToolSpecification route =
                spec(TravelSchemas.routeDistance(), tools::routeDistance);
        McpServerFeatures.SyncToolSpecification past =
                spec(TravelSchemas.pastTrips(), tools::pastTrips);

        McpSyncServer server = McpServer.sync(transport)
                .jsonMapper(mapper)
                .serverInfo("huginn-travel", "0.1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .validateToolInputs(false)
                .jsonSchemaValidator(new NoopSchemaValidator())
                .tools(route, past)
                .build();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.closeGracefully();
            } catch (RuntimeException ignored) {
                // процесс уже завершается
            }
        }, "travel-shutdown"));

        closed.await();
        server.closeGracefully();
    }

    private static McpServerFeatures.SyncToolSpecification spec(
            McpSchema.Tool tool, Function<java.util.Map<String, Object>, TravelCallResult> call) {
        return new McpServerFeatures.SyncToolSpecification(tool, (exchange, request) -> {
            TravelCallResult result = call.apply(request.arguments());
            return McpSchema.CallToolResult.builder()
                    .addTextContent(result.text())
                    .isError(result.error())
                    .build();
        });
    }
}
