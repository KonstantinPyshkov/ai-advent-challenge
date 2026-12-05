package ru.pyshkov.huginn.agent.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Самотест Qdrant-адаптера на локальном HTTP-стабе.
 *
 * <p>Проверяет создание коллекций, батч-upsert, разбор ответа поиска, не-2xx
 * ответ, пустой результат и пустое тело ответа. Docker, внешняя сеть и реальный
 * Qdrant не используются.</p>
 */
public final class QdrantVectorIndexSelfTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String SEARCH_RESPONSE = """
            {"result":{"points":[
              {"id":"11111111-1111-1111-1111-111111111111","score":0.91,
               "payload":{"chunk_id":"fixed-a-00000","strategy":"fixed",
                          "source":"data/documents/a.md","title":"a.md",
                          "section":"Раздел","text":"Первый абзац"}},
              {"id":"22222222-2222-2222-2222-222222222222","score":0.42,
               "payload":{"chunk_id":"fixed-a-00001","strategy":"fixed",
                          "source":"data/documents/a.md","title":"a.md",
                          "section":"Раздел","text":"Второй абзац"}}
            ]}}""";

    public static void main(String[] args) throws Exception {
        State state = new State();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> handle(exchange, state));
        server.start();
        HttpServer unhealthy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        unhealthy.createContext("/readyz", exchange -> respond(exchange, 503, "not ready"));
        unhealthy.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String unhealthyBase = "http://127.0.0.1:" + unhealthy.getAddress().getPort();
            run(base, unhealthyBase, state);
        } finally {
            server.stop(0);
            unhealthy.stop(0);
        }
        System.out.println("QdrantVectorIndexSelfTest OK");
    }

    private static void run(String base, String unhealthyBase, State state) {
        QdrantVectorIndex index = new QdrantVectorIndex(base, Duration.ofSeconds(2));
        require(index.healthy(), "healthy должен быть true при /readyz 200");
        require(!new QdrantVectorIndex(unhealthyBase, Duration.ofSeconds(2)).healthy(),
                "healthy должен быть false при /readyz 503");

        index.ensureCollection("test", 3);
        require(state.creates.get() == 1, "созданий коллекции: " + state.creates.get());
        require(state.createBodies.size() == 1, "тело создания не записано");
        JsonNode createBody = read(state.createBodies.get(0));
        require(createBody.path("vectors").path("size").asInt() == 3,
                "размерность в теле создания");
        require("Cosine".equals(createBody.path("vectors").path("distance").asText()),
                "метрика в теле создания");
        index.ensureCollection("test", 3);
        require(state.creates.get() == 1, "повторный ensure создал коллекцию заново");

        try {
            index.ensureCollection("test", 2);
            throw new AssertionError("ожидалась ошибка размерности коллекции");
        } catch (VectorIndexException e) {
            require(e.getMessage().contains("3") && e.getMessage().contains("2"),
                    "сообщение о размерности: " + e.getMessage());
        }

        List<VectorPoint> points = List.of(
                point("fixed-a-00000", "Первый абзац"),
                point("fixed-a-00001", "Второй абзац"));
        index.upsert("test", points);
        require(state.upserts.size() == 1, "upsert-запросов: " + state.upserts.size());
        require(state.requests.stream().anyMatch(request ->
                        request.equals("PUT /collections/test/points?wait=true")),
                "upsert без wait=true: " + state.requests);
        JsonNode upsert = read(state.upserts.get(0));
        JsonNode array = upsert.path("points");
        require(array.size() == 2, "точек в запросе: " + array.size());
        JsonNode first = array.get(0);
        String expectedUuid = UUID.nameUUIDFromBytes(
                "fixed-a-00000".getBytes(StandardCharsets.UTF_8)).toString();
        require(expectedUuid.equals(first.path("id").asText()),
                "id точки: " + first.path("id").asText());
        require(first.path("vector").size() == 3, "размерность вектора в запросе");
        require("fixed-a-00000".equals(first.path("payload").path("chunk_id").asText()),
                "payload.chunk_id: " + first.path("payload"));
        require("Первый абзац".equals(first.path("payload").path("text").asText()),
                "payload.text: " + first.path("payload"));
        require("data/documents/a.md".equals(first.path("payload").path("source").asText()),
                "payload.source: " + first.path("payload"));

        require(index.pointsCount("test") == 2, "pointsCount: " + index.pointsCount("test"));

        List<ScoredChunk> found = index.search("test", new float[]{0.1f, 0.2f, 0.3f}, 5);
        require(found.size() == 2, "найдено чанков: " + found.size());
        ScoredChunk chunk = found.get(0);
        require("fixed-a-00000".equals(chunk.chunkId()), "chunkId: " + chunk.chunkId());
        require("fixed".equals(chunk.strategy()), "strategy: " + chunk.strategy());
        require("data/documents/a.md".equals(chunk.source()), "source: " + chunk.source());
        require("a.md".equals(chunk.title()), "title: " + chunk.title());
        require("Раздел".equals(chunk.section()), "section: " + chunk.section());
        require("Первый абзац".equals(chunk.text()), "text: " + chunk.text());
        require(Math.abs(chunk.score() - 0.91) < 1e-9, "score: " + chunk.score());
        JsonNode query = read(state.queries.get(0));
        require(query.path("limit").asInt() == 5, "limit в запросе поиска");
        require(query.path("with_payload").asBoolean(), "with_payload в запросе поиска");
        require(query.path("query").size() == 3, "вектор в запросе поиска");

        require(index.search("empty", new float[]{1.0f, 0.0f, 0.0f}, 3).isEmpty(),
                "пустой result.points должен давать пустой список");
        require(index.search("noresult", new float[]{1.0f, 0.0f, 0.0f}, 3).isEmpty(),
                "отсутствующий result.points должен давать пустой список");

        index.ensureCollection("batch", 3);
        int batchOffset = state.upserts.size();
        List<VectorPoint> many = new ArrayList<>();
        for (int position = 0; position < 65; position++) {
            many.add(new VectorPoint("batch-" + position,
                    new float[]{position, 1.0f, 2.0f},
                    Map.of("chunk_id", "batch-" + position)));
        }
        index.upsert("batch", many);
        require(state.upserts.size() == batchOffset + 2,
                "батчей на 65 точек: " + (state.upserts.size() - batchOffset));
        require(read(state.upserts.get(batchOffset)).path("points").size() == 64,
                "первый батч не 64 точки");
        require(read(state.upserts.get(batchOffset + 1)).path("points").size() == 1,
                "второй батч не 1 точка");
        require(index.pointsCount("batch") == 65,
                "pointsCount batch: " + index.pointsCount("batch"));

        int upsertsBefore = state.upserts.size();
        index.upsert("test", List.of());
        require(state.upserts.size() == upsertsBefore, "пустой upsert сделал запрос");

        try {
            index.upsert("test", List.of(new VectorPoint("bad", new float[]{1.0f, 2.0f},
                    Map.of("chunk_id", "bad"))));
            throw new AssertionError("ожидалась ошибка размерности точки");
        } catch (VectorIndexException e) {
            require(e.getMessage().contains("2") && e.getMessage().contains("3"),
                    "сообщение о размерности точки: " + e.getMessage());
        }

        try {
            index.search("test", new float[]{1.0f}, 0);
            throw new AssertionError("ожидалась ошибка topK");
        } catch (IllegalArgumentException e) {
            require(e.getMessage().contains("topK"), "сообщение о topK: " + e.getMessage());
        }
        try {
            index.search("test", new float[0], 1);
            throw new AssertionError("ожидалась ошибка пустого вектора");
        } catch (IllegalArgumentException e) {
            require(e.getMessage().contains("Вектор"), "сообщение о векторе: " + e.getMessage());
        }

        try {
            index.recreateCollection("fail", 3);
            throw new AssertionError("ожидалась ошибка non-2xx");
        } catch (VectorIndexException e) {
            require(e.statusCode() == 500, "statusCode: " + e.statusCode());
            require(e.getMessage().contains("500"), "сообщение без кода: " + e.getMessage());
            require(e.getMessage().contains("boom"), "сообщение без тела: " + e.getMessage());
        }

        try {
            index.pointsCount("blank");
            throw new AssertionError("ожидалась ошибка пустого ответа");
        } catch (VectorIndexException e) {
            require(e.getMessage().contains("пустой"), "сообщение: " + e.getMessage());
        }

        try {
            index.pointsCount("absent");
            throw new AssertionError("ожидалась ошибка отсутствующей коллекции");
        } catch (VectorIndexException e) {
            require(e.getMessage().contains("не найдена"), "сообщение: " + e.getMessage());
        }

        int createsBefore = state.creates.get();
        int deletesBefore = state.deletes.get();
        index.recreateCollection("test", 3);
        require(state.deletes.get() == deletesBefore + 1,
                "удалений: " + state.deletes.get());
        require(state.creates.get() == createsBefore + 1,
                "созданий после recreate: " + state.creates.get());
        require(index.pointsCount("test") == 0,
                "после recreate точек: " + index.pointsCount("test"));
        index.ensureCollection("test", 3);
        require(state.creates.get() == createsBefore + 1,
                "ensure после recreate создал коллекцию повторно");
    }

    private static VectorPoint point(String chunkId, String text) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("chunk_id", chunkId);
        payload.put("strategy", "fixed");
        payload.put("source", "data/documents/a.md");
        payload.put("title", "a.md");
        payload.put("section", "Раздел");
        payload.put("text", text);
        return new VectorPoint(chunkId, new float[]{0.1f, 0.2f, 0.3f}, payload);
    }

    private static void handle(HttpExchange exchange, State state) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String rawQuery = exchange.getRequestURI().getRawQuery();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        state.requests.add(method + " " + path + (rawQuery == null ? "" : "?" + rawQuery));
        if (path.equals("/readyz")) {
            respond(exchange, 200, "ok");
            return;
        }
        if (!path.startsWith("/collections/")) {
            respond(exchange, 404, "{\"status\":\"not found\"}");
            return;
        }
        if (method.equals("POST") && path.endsWith("/points/query")) {
            state.queries.add(body);
            String name = collectionOfPoints(path);
            if (name.equals("empty")) {
                respond(exchange, 200, "{\"result\":{\"points\":[]}}");
            } else if (name.equals("noresult")) {
                respond(exchange, 200, "{\"result\":{}}");
            } else {
                respond(exchange, 200, SEARCH_RESPONSE);
            }
            return;
        }
        if (method.equals("PUT") && path.endsWith("/points")) {
            state.upserts.add(body);
            JsonNode points = read(body).path("points");
            int count = points.isArray() ? points.size() : 0;
            state.pointsCounts.merge(collectionOfPoints(path), count, Integer::sum);
            respond(exchange, 200, "{\"result\":{\"status\":\"completed\"}}");
            return;
        }
        String name = path.substring("/collections/".length());
        if (name.contains("/")) {
            respond(exchange, 404, "{\"status\":\"not found\"}");
            return;
        }
        if (name.equals("fail")) {
            respond(exchange, 500, "boom: backend unavailable");
            return;
        }
        if (name.equals("blank")) {
            respondEmpty(exchange);
            return;
        }
        switch (method) {
            case "GET" -> {
                Integer dim = state.dims.get(name);
                if (dim == null) {
                    respond(exchange, 404, "{\"status\":{\"error\":\"Not found\"}}");
                    return;
                }
                int count = state.pointsCounts.getOrDefault(name, 0);
                respond(exchange, 200, "{\"result\":{\"status\":\"green\","
                        + "\"points_count\":" + count + ",\"config\":{\"params\":"
                        + "{\"vectors\":{\"size\":" + dim + ",\"distance\":\"Cosine\"}}}}}");
            }
            case "PUT" -> {
                JsonNode root = read(body);
                int dim = root.path("vectors").path("size").asInt(0);
                if (dim <= 0) {
                    respond(exchange, 400, "{\"status\":{\"error\":\"bad size\"}}");
                    return;
                }
                state.dims.put(name, dim);
                state.pointsCounts.put(name, 0);
                state.createBodies.add(body);
                state.creates.incrementAndGet();
                respond(exchange, 200, "{\"result\":true}");
            }
            case "DELETE" -> {
                state.dims.remove(name);
                state.pointsCounts.remove(name);
                state.deletes.incrementAndGet();
                respond(exchange, 200, "{\"result\":true}");
            }
            default -> respond(exchange, 405, "{\"status\":\"method not allowed\"}");
        }
    }

    private static String collectionOfPoints(String path) {
        String rest = path.substring("/collections/".length());
        int slash = rest.indexOf('/');
        return slash < 0 ? rest : rest.substring(0, slash);
    }

    private static JsonNode read(String body) {
        try {
            return MAPPER.readTree(body);
        } catch (IOException e) {
            throw new IllegalStateException("Некорректный JSON в тесте: " + body, e);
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

    private static void respondEmpty(HttpExchange exchange) throws IOException {
        exchange.sendResponseHeaders(200, -1);
        exchange.close();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class State {
        final Map<String, Integer> dims = new ConcurrentHashMap<>();
        final Map<String, Integer> pointsCounts = new ConcurrentHashMap<>();
        final List<String> requests = new CopyOnWriteArrayList<>();
        final List<String> upserts = new CopyOnWriteArrayList<>();
        final List<String> queries = new CopyOnWriteArrayList<>();
        final List<String> createBodies = new CopyOnWriteArrayList<>();
        final AtomicInteger creates = new AtomicInteger();
        final AtomicInteger deletes = new AtomicInteger();
    }
}
