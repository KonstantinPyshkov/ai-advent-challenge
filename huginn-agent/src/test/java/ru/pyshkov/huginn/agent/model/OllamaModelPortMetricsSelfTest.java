package ru.pyshkov.huginn.agent.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ProviderOptions;
import ru.pyshkov.huginn.core.Role;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Самотест метрик Ollama-порта на локальном фейковом NDJSON-сервере. */
public final class OllamaModelPortMetricsSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String NDJSON = String.join("\n",
            "{\"model\":\"test-model\",\"message\":{\"role\":\"assistant\",\"content\":\"Hel\"},\"done\":false}",
            "{\"model\":\"test-model\",\"message\":{\"role\":\"assistant\",\"content\":\"lo\"},\"done\":false}",
            "{\"model\":\"test-model\",\"message\":{\"role\":\"assistant\",\"content\":\"\"},\"done\":true,"
                    + "\"done_reason\":\"stop\",\"total_duration\":900000000,"
                    + "\"load_duration\":300000000,\"prompt_eval_duration\":100000000,"
                    + "\"eval_duration\":400000000,\"prompt_eval_count\":12,\"eval_count\":20}");

    private static final String NO_DELTA = "{\"model\":\"test-model\","
            + "\"message\":{\"role\":\"assistant\",\"content\":\"\"},"
            + "\"done\":true,\"done_reason\":\"stop\"}";

    public static void main(String[] args) throws Exception {
        AtomicReference<String> lastRequest = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            lastRequest.set(readBody(exchange));
            respond(exchange, 200, NDJSON);
        });
        server.createContext("/nodelta/api/chat", exchange -> {
            lastRequest.set(readBody(exchange));
            respond(exchange, 200, NO_DELTA);
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            metricsFromFinalChunk(base, lastRequest);
            optionsDefaultsWithoutProviderOptions(base, lastRequest);
            noDeltasMeansZeroTtft(base, lastRequest);
        } finally {
            server.stop(0);
        }
        System.out.println("OllamaModelPortMetricsSelfTest OK");
    }

    private static void metricsFromFinalChunk(String base, AtomicReference<String> lastRequest)
            throws Exception {
        OllamaModelPort port = new OllamaModelPort(base, "test-model",
                Duration.ofSeconds(2), false, 8192, 4096);
        List<AgentEvent> events = new ArrayList<>();
        ChatResult result = port.chat(command(new ProviderOptions(2048, "10m")), events::add);

        require("Hello".equals(result.content()), "content: " + result.content());
        ModelMetrics metrics = result.metrics();
        require(metrics != null, "ChatResult.metrics == null");
        require(metrics.loadMs() == 300, "loadMs: " + metrics.loadMs());
        require(metrics.promptEvalMs() == 100, "promptEvalMs: " + metrics.promptEvalMs());
        require(metrics.evalMs() == 400, "evalMs: " + metrics.evalMs());
        require(metrics.totalMs() == 900, "totalMs: " + metrics.totalMs());
        require(metrics.firstTokenMs() > 0, "firstTokenMs: " + metrics.firstTokenMs());
        require(metrics.promptEvalCount() == 12, "promptEvalCount: " + metrics.promptEvalCount());
        require(metrics.evalCount() == 20, "evalCount: " + metrics.evalCount());
        require(metrics.numCtx() == 2048, "numCtx: " + metrics.numCtx());
        require("test-model".equals(metrics.model()), "model: " + metrics.model());
        require("10m".equals(metrics.keepAlive()), "keepAlive: " + metrics.keepAlive());

        require(result.usage() != null, "usage == null");
        require(result.usage().metrics() != null, "usage.metrics == null");
        require(Math.abs(result.usage().tokensPerSecond() - 50.0) < 1e-9,
                "tokensPerSecond: " + result.usage().tokensPerSecond());

        boolean usageEvent = events.stream().anyMatch(event ->
                event instanceof AgentEvent.UsageUpdated updated
                        && updated.usage().metrics() != null
                        && updated.usage().metrics().evalMs() == 400);
        require(usageEvent, "AgentEvent.UsageUpdated без метрик");

        JsonNode request = JSON.readTree(lastRequest.get());
        require(request.path("options").path("num_ctx").asInt() == 2048,
                "num_ctx в запросе: " + request.path("options").path("num_ctx"));
        require("10m".equals(request.path("keep_alive").asText()),
                "keep_alive в запросе: " + request.path("keep_alive"));
    }

    private static void optionsDefaultsWithoutProviderOptions(String base,
                                                             AtomicReference<String> lastRequest)
            throws Exception {
        OllamaModelPort port = new OllamaModelPort(base, "test-model",
                Duration.ofSeconds(2), false, 8192, 4096);
        ChatCommand command = new ChatCommand(List.of(message()), List.of(),
                0.2, 256, true, List.of(), "chat");
        ChatResult result = port.chat(command);

        JsonNode request = JSON.readTree(lastRequest.get());
        require(request.path("options").path("num_ctx").asInt() == 4096,
                "без options должен действовать num_ctx порта: "
                        + request.path("options").path("num_ctx"));
        require(request.path("keep_alive").isMissingNode(),
                "keep_alive не должен отправляться без options");
        require(result.metrics() != null && result.metrics().numCtx() == 4096,
                "metrics.numCtx: " + (result.metrics() == null ? null : result.metrics().numCtx()));
    }

    private static void noDeltasMeansZeroTtft(String base, AtomicReference<String> lastRequest)
            throws Exception {
        OllamaModelPort port = new OllamaModelPort(base + "/nodelta", "test-model",
                Duration.ofSeconds(2), false, 8192, 4096);
        ChatResult result = port.chat(command(null));
        require(result.metrics() != null, "metrics == null");
        require(result.metrics().firstTokenMs() == 0,
                "без дельт firstTokenMs: " + result.metrics().firstTokenMs());
    }

    private static ChatCommand command(ProviderOptions options) {
        return new ChatCommand(List.of(message()), List.of(),
                0.2, 256, true, List.of(), "chat", options);
    }

    private static AgentMessage message() {
        return new AgentMessage("m1", Role.USER, "Привет", List.of(), null, null, null,
                Instant.now());
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type",
                "application/x-ndjson; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
