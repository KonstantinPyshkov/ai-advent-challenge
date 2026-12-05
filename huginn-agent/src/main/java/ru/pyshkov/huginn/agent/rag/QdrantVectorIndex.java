package ru.pyshkov.huginn.agent.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * REST-адаптер Qdrant без клиентской библиотеки.
 *
 * <p>Использует Qdrant HTTP API v1.20: {@code PUT /collections/{name}},
 * {@code GET /collections/{name}}, {@code DELETE /collections/{name}},
 * {@code PUT /collections/{name}/points?wait=true},
 * {@code POST /collections/{name}/points/query} и {@code GET /readyz}.
 * Точки загружаются батчами по 64; идентификатор точки — детерминированный UUID
 * из {@code chunk_id}. При не-2xx ответе, таймауте, сетевой ошибке или
 * некорректном ответе выбрасывается {@link VectorIndexException} с HTTP-кодом
 * и сокращённым телом ответа.</p>
 */
public final class QdrantVectorIndex implements VectorIndexPort {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int UPSERT_BATCH_SIZE = 64;
    private static final int MAX_ERROR_BODY = 300;
    private static final String CONTENT_TYPE = "application/json";

    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient client;
    private final Map<String, Integer> dimensions = new ConcurrentHashMap<>();

    /**
     * Создаёт адаптер.
     *
     * @param baseUrl адрес Qdrant, например {@code http://127.0.0.1:6333}
     * @param timeout таймаут одного HTTP-запроса
     */
    public QdrantVectorIndex(String baseUrl, Duration timeout) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("Адрес Qdrant обязателен");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("Таймаут запроса к Qdrant должен быть положительным");
        }
        String normalized = baseUrl.strip();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("Адрес Qdrant обязателен");
        }
        try {
            URI.create(normalized);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Некорректный адрес Qdrant: " + baseUrl, e);
        }
        this.baseUrl = normalized;
        this.timeout = timeout;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public void ensureCollection(String collection, int dim) {
        requireCollection(collection);
        requireDimension(dim);
        CollectionInfo info = collectionInfo(collection);
        if (info == null) {
            createCollection(collection, dim);
            dimensions.put(collection, dim);
            return;
        }
        if (info.dimension() > 0 && info.dimension() != dim) {
            throw new VectorIndexException("Коллекция " + collection
                    + " уже существует с размерностью " + info.dimension()
                    + ", а ожидалась " + dim
                    + "; для смены размерности коллекцию нужно пересоздать");
        }
        if (info.dimension() > 0) {
            dimensions.put(collection, info.dimension());
        }
    }

    @Override
    public void recreateCollection(String collection, int dim) {
        requireCollection(collection);
        requireDimension(dim);
        deleteCollection(collection);
        createCollection(collection, dim);
        dimensions.put(collection, dim);
    }

    @Override
    public void upsert(String collection, List<VectorPoint> points) {
        requireCollection(collection);
        if (points == null) {
            throw new IllegalArgumentException("Список точек обязателен");
        }
        if (points.isEmpty()) {
            return;
        }
        int expectedDim = expectedDimension(collection);
        for (int index = 0; index < points.size(); index++) {
            VectorPoint point = points.get(index);
            if (point == null) {
                throw new VectorIndexException("Точка #" + index + " отсутствует");
            }
            if (expectedDim > 0 && point.vector().length != expectedDim) {
                throw new VectorIndexException("Точка " + point.id()
                        + ": размерность вектора " + point.vector().length
                        + " вместо " + expectedDim + " в коллекции " + collection);
            }
        }
        for (int offset = 0; offset < points.size(); offset += UPSERT_BATCH_SIZE) {
            List<VectorPoint> batch = points.subList(offset,
                    Math.min(points.size(), offset + UPSERT_BATCH_SIZE));
            HttpResponse<String> response = send("PUT",
                    "/collections/" + collection + "/points?wait=true", upsertBody(batch));
            requireSuccess(response, "запись точек в коллекцию " + collection);
        }
    }

    @Override
    public List<ScoredChunk> search(String collection, float[] vector, int topK) {
        requireCollection(collection);
        if (topK <= 0) {
            throw new IllegalArgumentException("topK должен быть положительным: " + topK);
        }
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("Вектор запроса обязателен и не может быть пустым");
        }
        ObjectNode body = MAPPER.createObjectNode();
        ArrayNode query = body.putArray("query");
        for (float value : vector) {
            query.add(value);
        }
        body.put("limit", topK);
        body.put("with_payload", true);
        HttpResponse<String> response = send("POST",
                "/collections/" + collection + "/points/query", body.toString());
        requireSuccess(response, "поиск в коллекции " + collection);
        JsonNode root = parse(response.body(), "поиск в коллекции " + collection);
        JsonNode points = root.path("result").path("points");
        if (!points.isArray()) {
            return List.of();
        }
        List<ScoredChunk> found = new ArrayList<>(points.size());
        for (JsonNode point : points) {
            JsonNode payload = point.path("payload");
            String chunkId = payloadText(payload, "chunk_id");
            if (chunkId == null || chunkId.isBlank()) {
                chunkId = textOf(point.get("id"));
            }
            found.add(new ScoredChunk(
                    chunkId,
                    payloadText(payload, "strategy"),
                    payloadText(payload, "source"),
                    payloadText(payload, "title"),
                    payloadText(payload, "section"),
                    payloadText(payload, "text"),
                    point.path("score").asDouble(0.0)));
        }
        return found;
    }

    @Override
    public int pointsCount(String collection) {
        requireCollection(collection);
        CollectionInfo info = collectionInfo(collection);
        if (info == null) {
            throw new VectorIndexException("Коллекция " + collection
                    + " не найдена в Qdrant: " + baseUrl);
        }
        return info.pointsCount();
    }

    @Override
    public boolean healthy() {
        try {
            HttpResponse<String> response = send("GET", "/readyz", null);
            return response.statusCode() >= 200 && response.statusCode() < 300;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private int expectedDimension(String collection) {
        Integer cached = dimensions.get(collection);
        if (cached != null && cached > 0) {
            return cached;
        }
        CollectionInfo info = collectionInfo(collection);
        if (info == null) {
            throw new VectorIndexException("Коллекция " + collection
                    + " не найдена в Qdrant: " + baseUrl);
        }
        if (info.dimension() > 0) {
            dimensions.put(collection, info.dimension());
        }
        return info.dimension();
    }

    private CollectionInfo collectionInfo(String collection) {
        HttpResponse<String> response = send("GET", "/collections/" + collection, null);
        if (response.statusCode() == 404) {
            return null;
        }
        requireSuccess(response, "чтение коллекции " + collection);
        JsonNode root = parse(response.body(), "чтение коллекции " + collection);
        JsonNode result = root.path("result");
        JsonNode vectors = result.path("config").path("params").path("vectors");
        return new CollectionInfo(vectorDimension(vectors),
                result.path("points_count").asInt(0));
    }

    private void createCollection(String collection, int dim) {
        ObjectNode body = MAPPER.createObjectNode();
        ObjectNode vectors = body.putObject("vectors");
        vectors.put("size", dim);
        vectors.put("distance", "Cosine");
        HttpResponse<String> response = send("PUT", "/collections/" + collection, body.toString());
        requireSuccess(response, "создание коллекции " + collection
                + " размерности " + dim);
    }

    private void deleteCollection(String collection) {
        HttpResponse<String> response = send("DELETE", "/collections/" + collection, null);
        dimensions.remove(collection);
        if (response.statusCode() == 404) {
            return;
        }
        requireSuccess(response, "удаление коллекции " + collection);
    }

    private String upsertBody(List<VectorPoint> points) {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode array = root.putArray("points");
        for (VectorPoint point : points) {
            ObjectNode node = array.addObject();
            node.put("id", wireId(point.id()));
            ArrayNode vector = node.putArray("vector");
            for (float value : point.vector()) {
                vector.add(value);
            }
            ObjectNode payload = node.putObject("payload");
            for (Map.Entry<String, Object> entry : point.payload().entrySet()) {
                payload.set(entry.getKey(), MAPPER.valueToTree(entry.getValue()));
            }
        }
        return root.toString();
    }

    private HttpResponse<String> send(String method, String path, String body) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(timeout);
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", CONTENT_TYPE);
            builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        try {
            return client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException e) {
            throw new VectorIndexException("Таймаут запроса к Qdrant ("
                    + timeout.toMillis() + " мс): " + baseUrl, e);
        } catch (IOException e) {
            throw new VectorIndexException("Сетевая ошибка при запросе к Qdrant "
                    + baseUrl + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VectorIndexException("Запрос к Qdrant прерван", e);
        }
    }

    private static void requireSuccess(HttpResponse<String> response, String action) {
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return;
        }
        throw new VectorIndexException(status, "Qdrant: " + action + " — HTTP "
                + status + ": " + shorten(response.body()));
    }

    private static JsonNode parse(String body, String action) {
        if (body == null || body.isBlank()) {
            throw new VectorIndexException("Qdrant вернул пустой ответ при: " + action);
        }
        try {
            JsonNode root = MAPPER.readTree(body);
            if (root == null) {
                throw new VectorIndexException("Qdrant вернул пустой ответ при: " + action);
            }
            return root;
        } catch (IOException e) {
            throw new VectorIndexException("Qdrant вернул не-JSON ответ при: "
                    + action + ": " + shorten(body), e);
        }
    }

    private static int vectorDimension(JsonNode vectors) {
        if (vectors == null || vectors.isMissingNode() || vectors.isNull()) {
            return 0;
        }
        if (vectors.path("size").canConvertToInt()) {
            return vectors.path("size").asInt();
        }
        Iterator<JsonNode> children = vectors.elements();
        while (children.hasNext()) {
            JsonNode child = children.next();
            if (child.path("size").canConvertToInt()) {
                return child.path("size").asInt();
            }
        }
        return 0;
    }

    private static String payloadText(JsonNode payload, String field) {
        if (payload == null || payload.isMissingNode() || payload.isNull()) {
            return null;
        }
        JsonNode value = payload.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static String textOf(JsonNode node) {
        return node == null || node.isNull() ? null : node.asText();
    }

    private static String wireId(String chunkId) {
        return UUID.nameUUIDFromBytes(chunkId.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static void requireCollection(String collection) {
        if (collection == null || collection.isBlank()) {
            throw new IllegalArgumentException("Имя коллекции обязательно");
        }
        if (collection.contains("/") || collection.contains("?") || collection.contains("#")) {
            throw new IllegalArgumentException("Некорректное имя коллекции: " + collection);
        }
    }

    private static void requireDimension(int dim) {
        if (dim <= 0) {
            throw new IllegalArgumentException("Размерность вектора должна быть положительной: " + dim);
        }
    }

    private static String shorten(String body) {
        if (body == null) {
            return "<пустой ответ>";
        }
        String flat = body.replace('\n', ' ').strip();
        if (flat.isBlank()) {
            return "<пустой ответ>";
        }
        if (flat.length() <= MAX_ERROR_BODY) {
            return flat;
        }
        return flat.substring(0, MAX_ERROR_BODY) + "…";
    }

    private record CollectionInfo(int dimension, int pointsCount) {
    }
}
