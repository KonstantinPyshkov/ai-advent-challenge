package ru.pyshkov.huginn.mcp.pipeline;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import ru.pyshkov.huginn.mcp.JacksonMcpJsonMapper;
import ru.pyshkov.huginn.mcp.NoopSchemaValidator;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.function.Function;

/**
 * Точка входа MCP-сервера цепочки: три шага, stdio, завершение по EOF.
 * Записи шагов и готовые выжимки лежат на named volume {@code /data}.
 */
public final class PipelineServerMain {

    private PipelineServerMain() {
    }

    public static void main(String[] args) throws Exception {
        String dbPath = System.getProperty("huginn.pipeline.db",
                System.getenv().getOrDefault("HUGINN_PIPELINE_DB", "/data/pipeline.db"));
        String outDir = System.getProperty("huginn.pipeline.out",
                System.getenv().getOrDefault("HUGINN_PIPELINE_OUT", "/data/out"));
        PipelineTools tools = new PipelineTools(new Corpus(), new StepStore(dbPath),
                new VolumeFileStore(Path.of(outDir)));

        CountDownLatch closed = new CountDownLatch(1);
        InputStream stdin = new EofAwareInputStream(System.in, closed);
        JacksonMcpJsonMapper mapper = new JacksonMcpJsonMapper();
        StdioServerTransportProvider transport = new StdioServerTransportProvider(
                mapper, stdin, System.out);

        McpServerFeatures.SyncToolSpecification search =
                spec(PipelineSchemas.search(), tools::search);
        McpServerFeatures.SyncToolSpecification summarize =
                spec(PipelineSchemas.summarize(), tools::summarize);
        McpServerFeatures.SyncToolSpecification save =
                spec(PipelineSchemas.save(), tools::save);

        McpSyncServer server = McpServer.sync(transport)
                .jsonMapper(mapper)
                .serverInfo("huginn-pipeline", "0.1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .validateToolInputs(false)
                .jsonSchemaValidator(new NoopSchemaValidator())
                .tools(search, summarize, save)
                .build();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.closeGracefully();
            } catch (RuntimeException ignored) {
                // процесс уже завершается
            }
        }, "pipeline-shutdown"));

        closed.await();
        server.closeGracefully();
    }

    private static McpServerFeatures.SyncToolSpecification spec(
            McpSchema.Tool tool, Function<java.util.Map<String, Object>, CallResult> call) {
        return new McpServerFeatures.SyncToolSpecification(tool, (exchange, request) -> {
            CallResult result = call.apply(request.arguments());
            return McpSchema.CallToolResult.builder()
                    .addTextContent(result.text())
                    .isError(result.error())
                    .build();
        });
    }
}
