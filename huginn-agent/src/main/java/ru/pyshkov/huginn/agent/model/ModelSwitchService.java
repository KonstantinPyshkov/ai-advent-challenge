package ru.pyshkov.huginn.agent.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.core.ModelPort;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Переключение локальной модели Ollama: список моделей, состояние загрузки,
 * выгрузка старой и загрузка новой. Работает без Spring, поэтому может
 * использоваться из панели управления и из тестов.
 */
public final class ModelSwitchService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration CONTROL_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration LOAD_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration UNLOAD_WAIT = Duration.ofSeconds(15);
    private static final long UNLOAD_POLL_MS = 200;
    private static final String DEFAULT_KEEP_ALIVE = "30m";
    private static final String PROVIDER = "ollama";

    private final String baseUrl;
    private final ModelPortFactory factory;
    private final DelegatingModelPort modelPort;
    private final String defaultKeepAlive;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(CONTROL_TIMEOUT)
            .build();

    private String currentModel;
    private int currentNumCtx;
    private String currentKeepAlive;
    private long lastLoadMs;

    public ModelSwitchService(String ollamaUrl, ModelPortFactory factory,
                              DelegatingModelPort modelPort) {
        this(ollamaUrl, factory, modelPort, DEFAULT_KEEP_ALIVE);
    }

    public ModelSwitchService(String ollamaUrl, ModelPortFactory factory,
                              DelegatingModelPort modelPort, String defaultKeepAlive) {
        this.baseUrl = ollamaUrl.replaceAll("/+$", "");
        this.factory = factory;
        this.modelPort = modelPort;
        this.currentNumCtx = factory.defaultNumCtx();
        this.defaultKeepAlive = defaultKeepAlive == null || defaultKeepAlive.isBlank()
                ? DEFAULT_KEEP_ALIVE : defaultKeepAlive;
        this.currentKeepAlive = this.defaultKeepAlive;
    }

    /** Текущая модель сервиса или null, пока не задана. */
    public String currentModel() {
        return currentModel;
    }

    public int currentNumCtx() {
        return currentNumCtx;
    }

    public String currentKeepAlive() {
        return currentKeepAlive;
    }

    /**
     * Запоминает стартовую модель без обращения к Ollama: первое переключение
     * должно знать, кого выгружать, но старт приложения не делает сети.
     */
    public synchronized void markInitial(String model) {
        if (model == null || model.isBlank()) {
            return;
        }
        this.currentModel = model.strip();
        this.lastLoadMs = 0;
    }

    /** Модель из /api/tags с признаком загрузки из /api/ps. */
    public record LocalModel(String name, long sizeBytes, boolean loaded, long vramBytes) {
    }

    /** Результат переключения: что загрузили и что выгрузили. */
    public record SwitchResult(String model, String provider, int numCtx, String keepAlive,
                               long loadMs, String unloadedModel) {
    }

    public List<LocalModel> listLocalModels() {
        Map<String, long[]> running = readRunning();
        JsonNode tags = getJson("/api/tags");
        Map<String, LocalModel> models = new LinkedHashMap<>();
        JsonNode items = tags.path("models");
        if (items.isArray()) {
            for (JsonNode item : items) {
                String name = name(item);
                if (name.isBlank()) {
                    continue;
                }
                long[] state = running.get(name);
                models.put(name, new LocalModel(
                        name,
                        item.path("size").asLong(0),
                        state != null,
                        state == null ? 0 : state[1]));
            }
        }
        for (Map.Entry<String, long[]> entry : running.entrySet()) {
            models.putIfAbsent(entry.getKey(), new LocalModel(
                    entry.getKey(), entry.getValue()[0], true, entry.getValue()[1]));
        }
        return new ArrayList<>(models.values());
    }

    public List<LocalModel> runningModels() {
        List<LocalModel> models = new ArrayList<>();
        for (Map.Entry<String, long[]> entry : readRunning().entrySet()) {
            models.add(new LocalModel(
                    entry.getKey(), entry.getValue()[0], true, entry.getValue()[1]));
        }
        return models;
    }

    /**
     * Выгружает все модели из /api/ps, кроме целевой и эмбеддингов, загружает
     * новую модель и подменяет делегат. Повторный вызов с теми же параметрами
     * не делает ни одного HTTP-запроса.
     */
    public synchronized SwitchResult switchTo(String model, Integer numCtx, String keepAlive) {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Не задана модель для переключения");
        }
        int effectiveNumCtx = numCtx != null ? numCtx : factory.defaultNumCtx();
        String effectiveKeepAlive = keepAlive == null || keepAlive.isBlank()
                ? defaultKeepAlive : keepAlive;

        if (model.equals(currentModel)
                && effectiveNumCtx == currentNumCtx
                && effectiveKeepAlive.equals(currentKeepAlive)) {
            return new SwitchResult(model, PROVIDER, effectiveNumCtx, effectiveKeepAlive,
                    lastLoadMs, null);
        }

        String oldModel = currentModel;
        List<String> unloaded = new ArrayList<>();
        try {
            for (String running : unloadCandidates(model)) {
                unload(running);
                unloaded.add(running);
            }

            long loadMs = load(model, effectiveKeepAlive);
            ModelPort newPort = factory.createDelegate(PROVIDER, model,
                    effectiveNumCtx, effectiveKeepAlive);
            modelPort.set(newPort);
            currentModel = model;
            currentNumCtx = effectiveNumCtx;
            currentKeepAlive = effectiveKeepAlive;
            lastLoadMs = loadMs;
            return new SwitchResult(model, PROVIDER, effectiveNumCtx, effectiveKeepAlive,
                    loadMs, unloaded.isEmpty() ? null : String.join(",", unloaded));
        } catch (RuntimeException e) {
            // Старая модель уже выгружена: старый порт стал нерабочим,
            // поэтому не оставляем его в делегате и сбрасываем состояние.
            if (oldModel != null && unloaded.contains(oldModel)) {
                currentModel = null;
                lastLoadMs = 0;
                modelPort.clear();
            }
            throw e;
        }
    }

    /**
     * Модели из /api/ps, которые надо выгрузить перед загрузкой целевой.
     * Целевую не трогаем, эмбеддинги (bge/embed) нужны RAG и остаются в памяти.
     */
    private List<String> unloadCandidates(String target) {
        List<String> candidates = new ArrayList<>();
        for (String name : readRunning().keySet()) {
            if (name.equals(target) || isEmbedding(name)) {
                continue;
            }
            candidates.add(name);
        }
        // Порядок в /api/ps не гарантирован: сортируем ради стабильного ответа.
        Collections.sort(candidates);
        return candidates;
    }

    private static boolean isEmbedding(String model) {
        String name = model.toLowerCase(Locale.ROOT);
        return name.contains("bge") || name.contains("embed");
    }

    private void unload(String model) {
        ObjectNode body = JSON.createObjectNode();
        body.put("model", model);
        body.put("keep_alive", 0);
        postJson("/api/generate", body, CONTROL_TIMEOUT, "выгрузить модель " + model);

        long deadline = System.nanoTime() + UNLOAD_WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            if (!readRunning().containsKey(model)) {
                return;
            }
            try {
                Thread.sleep(UNLOAD_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Выгрузка модели " + model + " прервана", e);
            }
        }
        if (readRunning().containsKey(model)) {
            throw new IllegalStateException(
                    "Модель " + model + " не выгрузилась за " + UNLOAD_WAIT.toSeconds() + " с");
        }
    }

    private long load(String model, String keepAlive) {
        ObjectNode body = JSON.createObjectNode();
        body.put("model", model);
        body.put("keep_alive", keepAlive);
        JsonNode response = postJson("/api/generate", body, LOAD_TIMEOUT,
                "загрузить модель " + model);
        long loadNs = response.path("load_duration").asLong(0);
        return loadNs <= 0 ? 0 : loadNs / 1_000_000;
    }

    /** /api/ps: имя → [size, size_vram]. */
    private Map<String, long[]> readRunning() {
        JsonNode root = getJson("/api/ps");
        Map<String, long[]> running = new LinkedHashMap<>();
        JsonNode items = root.path("models");
        if (items.isArray()) {
            for (JsonNode item : items) {
                String name = name(item);
                if (name.isBlank()) {
                    continue;
                }
                running.put(name, new long[]{
                        item.path("size").asLong(0),
                        item.path("size_vram").asLong(0)});
            }
        }
        return running;
    }

    private JsonNode getJson(String path) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(CONTROL_TIMEOUT)
                .GET()
                .build();
        return send(request, "получить состояние Ollama");
    }

    private JsonNode postJson(String path, ObjectNode body, Duration timeout, String action) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        body.toString(), StandardCharsets.UTF_8))
                .build();
        return send(request, action);
    }

    private JsonNode send(HttpRequest request, String action) {
        try {
            HttpResponse<String> response = http.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Не удалось " + action
                        + ": Ollama ответила HTTP " + response.statusCode());
            }
            String payload = response.body();
            return payload == null || payload.isBlank()
                    ? JSON.createObjectNode() : JSON.readTree(payload);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Не удалось " + action + ": Ollama недоступна", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Не удалось " + action + ": запрос прерван", e);
        }
    }

    private static String name(JsonNode item) {
        String name = item.path("name").asText("");
        if (name.isBlank()) {
            name = item.path("model").asText("");
        }
        return name;
    }
}
