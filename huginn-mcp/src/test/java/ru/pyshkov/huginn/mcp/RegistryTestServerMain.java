package ru.pyshkov.huginn.mcp;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/** Тестовый MCP-сервер: один инструмент shared, отвечает своим именем. */
public final class RegistryTestServerMain {

    private RegistryTestServerMain() {
    }

    public static void main(String[] args) throws Exception {
        String name = args.length > 0 ? args[0] : "test";
        CountDownLatch closed = new CountDownLatch(1);
        InputStream stdin = new EofAwareInputStream(System.in, closed);
        JacksonMcpJsonMapper mapper = new JacksonMcpJsonMapper();
        StdioServerTransportProvider transport = new StdioServerTransportProvider(
                mapper, stdin, System.out);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", Map.of());
        schema.put("additionalProperties", false);
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("shared")
                .description("Тестовый инструмент сервера " + name)
                .inputSchema(schema)
                .build();
        McpServerFeatures.SyncToolSpecification spec =
                new McpServerFeatures.SyncToolSpecification(tool, (exchange, request) ->
                        McpSchema.CallToolResult.builder()
                                .addTextContent(name)
                                .isError(false)
                                .build());

        McpSyncServer server = McpServer.sync(transport)
                .jsonMapper(mapper)
                .serverInfo("registry-test-" + name, "1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .validateToolInputs(false)
                .jsonSchemaValidator(new NoopSchemaValidator())
                .tools(spec)
                .build();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.closeGracefully();
            } catch (RuntimeException ignored) {
                // процесс уже завершается
            }
        }, "registry-test-shutdown"));

        closed.await();
        server.closeGracefully();
    }

    private static final class EofAwareInputStream extends FilterInputStream {

        private final CountDownLatch eof;

        private EofAwareInputStream(InputStream in, CountDownLatch eof) {
            super(in);
            this.eof = eof;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value == -1) {
                eof.countDown();
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = super.read(buffer, offset, length);
            if (read == -1) {
                eof.countDown();
            }
            return read;
        }
    }
}
