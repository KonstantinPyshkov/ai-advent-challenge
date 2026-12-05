package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.rag.RagEvaluation;
import ru.pyshkov.huginn.agent.rag.VectorIndexPort;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;

/**
 * Проверка готовности RAG по запросу.
 *
 * <p>На старте приложения сетевых вызовов нет: Qdrant, Ollama и файлы
 * проверяются в момент вызова {@link #status()}. Любая проблема делает
 * {@code available=false}, а {@code reason} содержит первую конкретную причину
 * в порядке: конфиг, Qdrant, Ollama, локальный индекс, вопросы проверки.</p>
 */
public final class RagStatusService {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration OLLAMA_TIMEOUT = Duration.ofSeconds(2);

    /**
     * Статус RAG для UI.
     *
     * @param enabled       RAG включён в конфиге
     * @param available     все проверки прошли
     * @param reason        первая конкретная причина недоступности или {@code null}
     * @param strategy      стратегия нарезки
     * @param collection    основная коллекция
     * @param topK          число фрагментов
     * @param retrieveTopK  кандидатов до фильтрации
     * @param threshold     порог косинусной близости
     * @param points        точек в основной коллекции; {@code null}, если неизвестно
     * @param indexChunks   чанков выбранной стратегии в SQLite-индексе
     * @param structuralChunks чанков стратегии structural
     * @param fixedChunks   чанков стратегии fixed
     * @param embeddingModel модель эмбеддингов
     * @param ollamaUp      Ollama отвечает и содержит модель
     * @param qdrantUp      Qdrant отвечает
     * @param evalQuestions файл вопросов RAG-проверки существует
     * @param lastEvalAt    момент последнего отчёта в ISO-8601 или {@code null}
     */
    public record Status(boolean enabled,
                         boolean available,
                         String reason,
                         String strategy,
                         String collection,
                         int topK,
                         int retrieveTopK,
                         double threshold,
                         Integer points,
                         int indexChunks,
                         int structuralChunks,
                         int fixedChunks,
                         String embeddingModel,
                         boolean ollamaUp,
                         boolean qdrantUp,
                         boolean evalQuestions,
                         String lastEvalAt) {
    }

    private final RagConfig config;
    private final VectorIndexPort index;
    private final DocumentIndexStore store;
    private final HttpClient client;

    /**
     * Создаёт сервис статуса.
     *
     * @param config конфигурация RAG
     * @param index  векторный индекс; не {@code null}
     * @param store  локальный индекс или {@code null}, если файла нет
     */
    public RagStatusService(RagConfig config, VectorIndexPort index, DocumentIndexStore store) {
        if (config == null) {
            throw new IllegalArgumentException("Конфигурация RAG обязательна");
        }
        if (index == null) {
            throw new IllegalArgumentException("Векторный индекс обязателен");
        }
        this.config = config;
        this.index = index;
        this.store = store;
        this.client = HttpClient.newBuilder()
                .connectTimeout(OLLAMA_TIMEOUT)
                .build();
    }

    /** Выполняет проверки и собирает статус. */
    public Status status() {
        boolean evalQuestions = isFile(config.evalQuestions());
        String lastEvalAt = lastEvalAt();

        if (!config.configured()) {
            return new Status(false, false, config.problem(), config.strategy(),
                    config.collection(), config.topK(), config.retrieveTopK(),
                    config.scoreThreshold(), null, 0, 0, 0, config.embeddingModel(),
                    false, false, evalQuestions, lastEvalAt);
        }
        if (!config.enabled()) {
            return new Status(false, false, "RAG выключен в config/rag.json",
                    config.strategy(), config.collection(), config.topK(),
                    config.retrieveTopK(), config.scoreThreshold(), null, 0, 0, 0,
                    config.embeddingModel(), false, false, evalQuestions, lastEvalAt);
        }

        String reason = null;
        boolean qdrantUp = false;
        Integer points = null;
        boolean ollamaUp = false;
        int indexChunks = 0;

        try {
            qdrantUp = index.healthy();
        } catch (RuntimeException e) {
            qdrantUp = false;
        }
        if (!qdrantUp) {
            reason = "Qdrant недоступен: " + config.qdrantUrl();
        } else {
            try {
                points = index.pointsCount(config.collection());
            } catch (RuntimeException e) {
                reason = "Коллекция " + config.collection() + " недоступна: " + message(e);
            }
        }

        ollamaUp = ollamaHasModel();
        if (reason == null && !ollamaUp) {
            reason = "Ollama " + config.ollamaUrl() + " не содержит модель "
                    + config.embeddingModel();
        }

        if (store == null) {
            if (reason == null) {
                reason = "Файл индекса не найден: " + config.indexDb();
            }
        } else {
            try {
                if (!store.hasStrategy(config.strategy())) {
                    if (reason == null) {
                        reason = "Стратегия " + config.strategy()
                                + " не найдена в индексе: " + config.indexDb();
                    }
                } else {
                    indexChunks = store.readChunks(config.strategy()).size();
                }
            } catch (RuntimeException e) {
                if (reason == null) {
                    reason = "Не удалось прочитать индекс " + config.indexDb()
                            + ": " + message(e);
                }
            }
        }

        if (reason == null && !evalQuestions) {
            reason = "Файл вопросов RAG-проверки не найден: " + config.evalQuestions();
        }

        int structuralChunks = chunksOf("structural");
        int fixedChunks = chunksOf("fixed");

        return new Status(true, reason == null, reason, config.strategy(),
                config.collection(), config.topK(), config.retrieveTopK(),
                config.scoreThreshold(), points, indexChunks, structuralChunks, fixedChunks,
                config.embeddingModel(), ollamaUp, qdrantUp, evalQuestions, lastEvalAt);
    }

    /**
     * Число чанков стратегии по метаданным, с откатом на чтение чанков.
     * Отсутствующая стратегия и ошибки чтения дают 0.
     */
    private int chunksOf(String strategy) {
        if (store == null) {
            return 0;
        }
        try {
            DocumentIndexStore.StrategyMeta meta = store.meta(strategy);
            if (meta != null) {
                return meta.chunks();
            }
            return store.hasStrategy(strategy) ? store.readChunks(strategy).size() : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /**
     * Проверяет {@code GET /api/tags}: в списке моделей есть настроенная.
     *
     * @return {@code true}, если Ollama ответила и модель найдена
     */
    private boolean ollamaHasModel() {
        String url = stripTrailing(config.ollamaUrl()) + "/api/tags";
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(OLLAMA_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return false;
            }
            JsonNode root = MAPPER.readTree(response.body());
            JsonNode models = root == null ? null : root.path("models");
            if (models == null || !models.isArray()) {
                return false;
            }
            for (JsonNode model : models) {
                String name = model.path("name").asText(model.path("model").asText(""));
                if (name.equals(config.embeddingModel())
                        || name.startsWith(config.embeddingModel() + ":")) {
                    return true;
                }
            }
            return false;
        } catch (IOException | RuntimeException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private String lastEvalAt() {
        Path path;
        try {
            path = Path.of(config.evalResults());
        } catch (RuntimeException e) {
            return null;
        }
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try {
            return RagEvaluation.load(path).generatedAt();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean isFile(String value) {
        try {
            return Files.isRegularFile(Path.of(value));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String stripTrailing(String url) {
        String value = url == null ? "" : url.strip();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank()
                ? e.getClass().getSimpleName().toLowerCase(Locale.ROOT)
                : text;
    }
}
