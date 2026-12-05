package ru.pyshkov.huginn.agent.index;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Клиент эмбеддингов Ollama ({@code POST <baseUrl>/api/embed}).
 *
 * <p>Тексты отправляются батчами по {@code batchSize}; тело запроса —
 * {@code {"model":"...","input":[...]}}, ответ — {@code {"embeddings":[[...],[...]]}}.
 * При не-200 ответе, таймауте, сетевой ошибке или несогласованных размерностях
 * выбрасывается {@link EmbeddingException}. Пустой список текстов не делает запроса.</p>
 */
public final class OllamaEmbeddingPort implements EmbeddingPort {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_ERROR_BODY = 300;

    private final String baseUrl;
    private final String model;
    private final int batchSize;
    private final Duration timeout;
    private final HttpClient client;
    private volatile int dimension;

    /**
     * Создаёт порт с батчем 16 и таймаутом запроса 120 секунд.
     *
     * @param baseUrl адрес Ollama, например {@code http://127.0.0.1:11434}
     * @param model   имя модели эмбеддингов
     */
    public OllamaEmbeddingPort(String baseUrl, String model) {
        this(baseUrl, model, 16, Duration.ofSeconds(120));
    }

    /**
     * Создаёт порт с заданными параметрами.
     *
     * @param baseUrl   адрес Ollama без завершающего {@code /}
     * @param model     имя модели эмбеддингов
     * @param batchSize положительный размер батча
     * @param timeout   таймаут одного HTTP-запроса
     */
    public OllamaEmbeddingPort(String baseUrl, String model, int batchSize, Duration timeout) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("Адрес Ollama обязателен");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Имя модели эмбеддингов обязательно");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("Размер батча должен быть положительным: " + batchSize);
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("Таймаут запроса должен быть положительным");
        }
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.model = model;
        this.batchSize = batchSize;
        this.timeout = timeout;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public int dimension() {
        return dimension;
    }

    /** Размер батча, которым отправляются тексты. */
    public int batchSize() {
        return batchSize;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (texts == null) {
            throw new IllegalArgumentException("Список текстов обязателен");
        }
        if (texts.isEmpty()) {
            return List.of();
        }
        List<float[]> result = new ArrayList<>(texts.size());
        for (int offset = 0; offset < texts.size(); offset += batchSize) {
            List<String> batch = texts.subList(offset, Math.min(texts.size(), offset + batchSize));
            result.addAll(requestBatch(batch));
        }
        return result;
    }

    private List<float[]> requestBatch(List<String> batch) {
        String body;
        try {
            body = MAPPER.writeValueAsString(Map.of("model", model, "input", batch));
        } catch (IOException e) {
            throw new EmbeddingException("Не удалось собрать запрос эмбеддинга", e);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/embed"))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException e) {
            throw new EmbeddingException("Таймаут запроса эмбеддинга ("
                    + timeout.toMillis() + " мс): " + baseUrl, e);
        } catch (IOException e) {
            throw new EmbeddingException("Сетевая ошибка при запросе эмбеддинга к "
                    + baseUrl + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EmbeddingException("Запрос эмбеддинга прерван", e);
        }
        if (response.statusCode() != 200) {
            throw new EmbeddingException(response.statusCode(),
                    "Ollama вернул HTTP " + response.statusCode() + ": " + shorten(response.body()));
        }
        return parse(response.body(), batch.size());
    }

    private List<float[]> parse(String body, int expected) {
        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (IOException e) {
            throw new EmbeddingException("Ollama вернул не-JSON ответ: " + shorten(body), e);
        }
        JsonNode embeddings = root == null ? null : root.get("embeddings");
        if (embeddings == null || !embeddings.isArray()) {
            throw new EmbeddingException("В ответе Ollama нет массива embeddings: " + shorten(body));
        }
        if (embeddings.size() != expected) {
            throw new EmbeddingException("Ollama вернул " + embeddings.size()
                    + " векторов вместо " + expected);
        }
        List<float[]> vectors = new ArrayList<>(expected);
        int dim = -1;
        for (JsonNode node : embeddings) {
            if (!node.isArray() || node.isEmpty()) {
                throw new EmbeddingException("Ollama вернул пустой или некорректный вектор");
            }
            if (dim < 0) {
                dim = node.size();
                if (dimension > 0 && dimension != dim) {
                    throw new EmbeddingException("Размерность эмбеддинга изменилась: было "
                            + dimension + ", стало " + dim);
                }
                dimension = dim;
            } else if (node.size() != dim) {
                throw new EmbeddingException("Разная размерность векторов в ответе: "
                        + dim + " и " + node.size());
            }
            float[] vector = new float[dim];
            for (int i = 0; i < dim; i++) {
                JsonNode value = node.get(i);
                if (!value.isNumber()) {
                    throw new EmbeddingException("Некорректное значение вектора: " + value);
                }
                vector[i] = (float) value.asDouble();
            }
            vectors.add(vector);
        }
        return vectors;
    }

    private static String shorten(String body) {
        if (body == null) {
            return "<пустой ответ>";
        }
        String flat = body.replace('\n', ' ').strip();
        if (flat.length() <= MAX_ERROR_BODY) {
            return flat;
        }
        return flat.substring(0, MAX_ERROR_BODY) + "…";
    }
}
