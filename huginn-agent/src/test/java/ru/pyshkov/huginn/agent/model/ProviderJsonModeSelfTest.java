package ru.pyshkov.huginn.agent.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ProviderOptions;
import ru.pyshkov.huginn.core.Role;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Самотест JSON-режима портов на локальных фейковых HTTP-серверах.
 * Внешней сети нет: Ollama и DeepSeek подменены на 127.0.0.1.
 */
public final class ProviderJsonModeSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OLLAMA_DONE = "{\"model\":\"test-model\","
            + "\"message\":{\"role\":\"assistant\",\"content\":\"{}\"},"
            + "\"done\":true,\"done_reason\":\"stop\"}";
    private static final String DEEPSEEK_SSE = String.join("\n",
            "data: {\"choices\":[{\"delta\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}],"
                    + "\"usage\":{\"prompt_tokens\":2,\"completion_tokens\":1}}",
            "",
            "data: [DONE]",
            "");

    public static void main(String[] args) throws Exception {
        AtomicReference<String> ollamaBody = new AtomicReference<>("");
        AtomicReference<String> deepSeekBody = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            ollamaBody.set(readBody(exchange));
            respond(exchange, 200, OLLAMA_DONE, "application/x-ndjson");
        });
        server.createContext("/chat/completions", exchange -> {
            deepSeekBody.set(readBody(exchange));
            respond(exchange, 200, DEEPSEEK_SSE, "text/event-stream");
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            ollamaJson(base, ollamaBody);
            ollamaWithoutJson(base, ollamaBody);
            deepSeekJson(base, deepSeekBody);
            deepSeekWithoutJson(base, deepSeekBody);
            providerOptions();
        } finally {
            server.stop(0);
        }
        System.out.println("ProviderJsonModeSelfTest OK");
    }

    private static void ollamaJson(String base, AtomicReference<String> body)
            throws Exception {
        OllamaModelPort port = new OllamaModelPort(base, "test-model",
                Duration.ofSeconds(2), false, 8192, 8192);
        port.chat(command(new ProviderOptions(8192, "5m", "json")));
        JsonNode request = JSON.readTree(body.get());
        require("json".equals(request.path("format").asText()),
                "Ollama format: " + request.path("format"));
        require(request.path("options").path("num_ctx").asInt() == 8192,
                "Ollama num_ctx");
    }

    private static void ollamaWithoutJson(String base, AtomicReference<String> body)
            throws Exception {
        OllamaModelPort port = new OllamaModelPort(base, "test-model",
                Duration.ofSeconds(2), false, 8192, 8192);
        port.chat(command(new ProviderOptions(2048, null)));
        JsonNode request = JSON.readTree(body.get());
        require(request.path("format").isMissingNode(),
                "Ollama format не должен появляться без json: " + request.path("format"));
        port.chat(command(new ProviderOptions(2048, null, "text")));
        JsonNode other = JSON.readTree(body.get());
        require(other.path("format").isMissingNode(),
                "Ollama format не должен появляться для text: " + other.path("format"));
    }

    private static void deepSeekJson(String base, AtomicReference<String> body)
            throws Exception {
        DeepSeekModelPort port = new DeepSeekModelPort(base, "deepseek-chat", "test-key",
                Duration.ofSeconds(2));
        port.chat(command(new ProviderOptions(null, null, "json")));
        JsonNode request = JSON.readTree(body.get());
        require("json_object".equals(request.path("response_format").path("type").asText()),
                "DeepSeek response_format: " + request.path("response_format"));
    }

    private static void deepSeekWithoutJson(String base, AtomicReference<String> body)
            throws Exception {
        DeepSeekModelPort port = new DeepSeekModelPort(base, "deepseek-chat", "test-key",
                Duration.ofSeconds(2));
        port.chat(command(new ProviderOptions(null, null)));
        JsonNode request = JSON.readTree(body.get());
        require(request.path("response_format").isMissingNode(),
                "DeepSeek response_format без json: " + request.path("response_format"));
    }

    private static void providerOptions() {
        ProviderOptions legacy = new ProviderOptions(1024, "10m");
        require(legacy.numCtx() == 1024 && "10m".equals(legacy.keepAlive()),
                "2-аргументный конструктор");
        require(legacy.responseFormat() == null, "legacy responseFormat");
        require(!legacy.json(), "legacy json");
        require(ProviderOptions.NONE.numCtx() == null
                        && ProviderOptions.NONE.keepAlive() == null
                        && ProviderOptions.NONE.responseFormat() == null,
                "NONE не все null");
    }

    private static ChatCommand command(ProviderOptions options) {
        return new ChatCommand(List.of(new AgentMessage("m1", Role.USER, "Привет",
                        List.of(), null, null, null, Instant.now())),
                List.of(), 0.0, 64, true, List.of(), "rag-control", options);
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, String body,
                                String contentType) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType + "; charset=utf-8");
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
