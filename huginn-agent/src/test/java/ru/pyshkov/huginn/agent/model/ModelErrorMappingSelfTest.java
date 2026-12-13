package ru.pyshkov.huginn.agent.model;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.Role;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Классификация отказов Ollama на локальной HTTP-заглушке: 404, тело про
 * память и обрыв NDJSON после двух строк дают коды {@code MODEL_NOT_FOUND},
 * {@code OUT_OF_MEMORY} и {@code STREAM_BROKEN} с русскими текстами.
 */
public final class ModelErrorMappingSelfTest {

    private static final String BROKEN_LINES = String.join("\n",
            "{\"message\":{\"role\":\"assistant\",\"content\":\"Hel\"},\"done\":false}",
            "{\"message\":{\"role\":\"assistant\",\"content\":\"lo\"},\"done\":false}")
            + "\n";

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/notfound/api/chat", exchange -> {
            readBody(exchange);
            respond(exchange, 404, "{\"error\":\"model 'nope' not found\"}");
        });
        server.createContext("/memory/api/chat", exchange -> {
            readBody(exchange);
            respond(exchange, 500, "{\"error\":\"model requires more system memory "
                    + "(12.0 GiB) than is available (9.0 GiB)\"}");
        });
        server.createContext("/broken/api/chat", exchange -> {
            readBody(exchange);
            brokenStream(exchange);
        });
        server.createContext("/cleanbreak/api/chat", exchange -> {
            readBody(exchange);
            // Полный ответ по длине, но без строки done:true — чистый EOF.
            respond(exchange, 200, BROKEN_LINES);
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            expectFailure(base + "/notfound", ModelFailureCode.MODEL_NOT_FOUND,
                    "не найдена в Ollama");
            expectFailure(base + "/memory", ModelFailureCode.OUT_OF_MEMORY,
                    "не хватило памяти");
            expectFailure(base + "/broken", ModelFailureCode.STREAM_BROKEN,
                    "соединение с моделью потеряно");
            expectCleanEof(base + "/cleanbreak");
        } finally {
            server.stop(0);
        }
        System.out.println("ModelErrorMappingSelfTest OK");
    }

    /** Чистое закрытие соединения без done:true — тоже STREAM_BROKEN. */
    private static void expectCleanEof(String base) {
        OllamaModelPort port = new OllamaModelPort(base, "test-model",
                Duration.ofSeconds(5), false, 8192, 4096);
        List<AgentEvent> events = new ArrayList<>();
        try {
            port.chat(command(), events::add);
            throw new AssertionError("ожидался отказ STREAM_BROKEN на чистом EOF");
        } catch (ModelException e) {
            require(e.code() == ModelFailureCode.STREAM_BROKEN,
                    "код на чистом EOF: " + e.code());
            require(e.getMessage() != null
                            && e.getMessage().contains("соединение с моделью потеряно"),
                    "текст на чистом EOF: " + e.getMessage());
        }
        StringBuilder partial = new StringBuilder();
        for (AgentEvent event : events) {
            if (event instanceof AgentEvent.ModelDelta delta) {
                partial.append(delta.text());
            }
        }
        require("Hello".equals(partial.toString()),
                "частичный текст до обрыва: " + partial);
    }

    private static void expectFailure(String base, ModelFailureCode code,
                                      String textPart) {
        OllamaModelPort port = new OllamaModelPort(base, "test-model",
                Duration.ofSeconds(5), false, 8192, 4096);
        try {
            port.chat(command(), event -> {
            });
            throw new AssertionError("ожидался отказ " + code);
        } catch (ModelException e) {
            require(e.code() == code, "код: " + e.code() + ", ждали " + code
                    + " (" + e.getMessage() + ")");
            require(e.getMessage() != null && e.getMessage().contains(textPart),
                    "текст отказа: " + e.getMessage());
            require(!e.getMessage().contains("Exception"),
                    "в тексте не должно быть имени исключения: " + e.getMessage());
        }
    }

    private static ChatCommand command() {
        AgentMessage message = new AgentMessage("m1", Role.USER, "Привет", List.of(),
                null, null, null, Instant.now());
        return new ChatCommand(List.of(message), List.of(), 0.2, 64, false,
                List.of(), "chat");
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type",
                "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    /** Две строки NDJSON при заявленной длине больше: клиент видит обрыв. */
    private static void brokenStream(HttpExchange exchange) throws IOException {
        byte[] bytes = BROKEN_LINES.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type",
                "application/x-ndjson; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length + 4096);
        var output = exchange.getResponseBody();
        output.write(bytes);
        output.flush();
        output.close();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
