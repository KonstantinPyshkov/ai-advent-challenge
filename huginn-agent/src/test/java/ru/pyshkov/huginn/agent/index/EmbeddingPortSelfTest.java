package ru.pyshkov.huginn.agent.index;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Самотест HTTP-порта эмбеддингов на локальном фейковом сервере (без внешней сети). */
public final class EmbeddingPortSelfTest {

    private static final String VECTORS = "{\"embeddings\":[[0.1,0.2],[0.3,0.4]]}";

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/api/embed", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, VECTORS);
        });
        server.createContext("/fail/api/embed", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 500, "boom: модель не загружена");
        });
        server.createContext("/slow/api/embed", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, VECTORS);
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            successfulBatch(base, requests);
            emptyInputDoesNotRequest(base, requests);
            serverErrorHasStatusCode(base);
            timeoutIsReported(base);
        } finally {
            server.stop(0);
        }
        System.out.println("EmbeddingPortSelfTest OK");
    }

    private static void successfulBatch(String base, AtomicInteger requests) {
        OllamaEmbeddingPort port = new OllamaEmbeddingPort(base, "test-model", 16,
                Duration.ofSeconds(2));
        int before = requests.get();
        List<float[]> vectors = port.embed(List.of("первый", "второй"));
        require(requests.get() == before + 1, "ожидался один запрос");
        require(vectors.size() == 2, "векторов: " + vectors.size());
        require(vectors.get(0).length == 2 && vectors.get(1).length == 2,
                "размерность векторов не 2");
        require(Math.abs(vectors.get(0)[0] - 0.1f) < 1e-6, "первое значение");
        require(Math.abs(vectors.get(1)[1] - 0.4f) < 1e-6, "последнее значение");
        require(port.dimension() == 2, "dimension: " + port.dimension());
        require("test-model".equals(port.model()), "model: " + port.model());
        require(port.batchSize() == 16, "batchSize: " + port.batchSize());
    }

    private static void emptyInputDoesNotRequest(String base, AtomicInteger requests) {
        OllamaEmbeddingPort port = new OllamaEmbeddingPort(base, "test-model");
        int before = requests.get();
        require(port.embed(List.of()).isEmpty(), "пустой вход дал векторы");
        require(requests.get() == before, "пустой вход сделал HTTP-запрос");
    }

    private static void serverErrorHasStatusCode(String base) {
        OllamaEmbeddingPort port = new OllamaEmbeddingPort(base + "/fail", "test-model", 16,
                Duration.ofSeconds(2));
        try {
            port.embed(List.of("текст"));
            throw new AssertionError("ожидалась EmbeddingException на HTTP 500");
        } catch (EmbeddingException e) {
            require(e.statusCode() == 500, "statusCode: " + e.statusCode());
            require(e.getMessage().contains("500"), "сообщение без кода: " + e.getMessage());
        }
    }

    private static void timeoutIsReported(String base) {
        OllamaEmbeddingPort port = new OllamaEmbeddingPort(base + "/slow", "test-model", 16,
                Duration.ofMillis(100));
        try {
            port.embed(List.of("текст"));
            throw new AssertionError("ожидалась EmbeddingException по таймауту");
        } catch (EmbeddingException e) {
            require(e.statusCode() == 0, "таймаут не должен иметь HTTP-код");
            require(e.getMessage().toLowerCase().contains("таймаут"),
                    "сообщение о таймауте: " + e.getMessage());
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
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
