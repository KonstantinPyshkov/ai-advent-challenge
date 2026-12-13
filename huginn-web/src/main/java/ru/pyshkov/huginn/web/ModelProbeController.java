package ru.pyshkov.huginn.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.model.ModelException;
import ru.pyshkov.huginn.agent.model.ModelSwitchService;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.ProviderOptions;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.Usage;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Измерительный запрос к текущей модели: одно сообщение пользователя без
 * системного промпта, инструментов, RAG и памяти. Нужен, чтобы честно мерить
 * «короткий vs длинный промпт» и лестницу {@code num_ctx} с малых значений.
 *
 * <p>Ответ ждётся целиком и отдаётся JSON: текст, метрики генерации и
 * расход токенов. Стриминга наружу нет.</p>
 */
@RestController
@RequestMapping("/api")
public class ModelProbeController {

    /** Предел ответа по умолчанию: измерительный запрос должен быть коротким. */
    private static final int DEFAULT_MAX_TOKENS = 128;
    /** Низкая температура: повторные замеры должны быть сопоставимы. */
    private static final double TEMPERATURE = 0.2;
    /** Признак запроса в записи {@link ru.pyshkov.huginn.agent.model.RecordingModelPort}. */
    private static final String PURPOSE = "probe";

    private final ModelPort model;
    private final ModelSwitchService models;
    private final GenerationTracker tracker;

    public ModelProbeController(ModelPort model, ModelSwitchService models,
                                GenerationTracker tracker) {
        this.model = model;
        this.models = models;
        this.tracker = tracker;
    }

    /**
     * Прямой вызов текущей модели без обвязки агента.
     *
     * @param request текст запроса, необязательные {@code numCtx} и
     *                {@code maxTokens}; {@code null} — тело не передано
     * @return 200 с {@code text}, {@code metrics} и {@code usage};
     *         409 — модель занята; 400 — пустой запрос;
     *         503 — модель недоступна или упала
     */
    @PostMapping("/models/probe")
    public ResponseEntity<Map<String, Object>> probe(
            @RequestBody(required = false) ProbeRequest request) {
        if (tracker.busy()) {
            return error(HttpStatus.CONFLICT, "модель занята");
        }
        String prompt = request == null ? null : request.prompt();
        if (prompt == null || prompt.isBlank()) {
            return error(HttpStatus.BAD_REQUEST, "пустой запрос");
        }

        int numCtx = request.numCtx() == null ? models.currentNumCtx() : request.numCtx();
        int maxTokens = request.maxTokens() == null
                ? DEFAULT_MAX_TOKENS : request.maxTokens();
        AgentMessage message = new AgentMessage(
                null, Role.USER, prompt, List.of(), null, null, null, null);
        ChatCommand command = new ChatCommand(
                List.of(message),
                List.of(),
                TEMPERATURE,
                maxTokens,
                true,
                List.of(),
                PURPOSE,
                new ProviderOptions(numCtx, null));

        ChatResult result;
        tracker.begin();
        try {
            // Пустой потребитель: стриминг наружу не нужен, TTFT берём из метрик.
            result = model.chat(command, event -> {
            });
        } catch (ModelException e) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, message(e));
        } catch (IllegalStateException e) {
            // Порт ещё не инициализирован: модель для запроса недоступна.
            return error(HttpStatus.SERVICE_UNAVAILABLE, message(e));
        } finally {
            tracker.end();
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("text", result.content() == null ? "" : result.content());
        response.put("metrics", metrics(result.metrics(), modelId(), numCtx));
        response.put("usage", usage(result.usage()));
        return ResponseEntity.ok(response);
    }

    /** Метрики генерации; неизвестные значения провайдера отдаём нулями. */
    private Map<String, Object> metrics(ModelMetrics metrics, String fallbackModel,
                                        int requestedNumCtx) {
        ModelMetrics source = metrics == null ? ModelMetrics.EMPTY : metrics;
        String model = source.model() == null || source.model().isBlank()
                ? fallbackModel : source.model();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("loadMs", source.loadMs());
        payload.put("firstTokenMs", source.firstTokenMs());
        payload.put("promptEvalMs", source.promptEvalMs());
        payload.put("evalMs", source.evalMs());
        payload.put("totalMs", source.totalMs());
        payload.put("promptEvalCount", source.promptEvalCount());
        payload.put("evalCount", source.evalCount());
        payload.put("numCtx", source.numCtx() > 0 ? source.numCtx() : requestedNumCtx);
        payload.put("modelSizeBytes", modelSizeBytes(model));
        return payload;
    }

    /**
     * Размер активной модели из {@code /api/tags}: {@code 0}, если имени нет
     * в списке или Ollama недоступна (метрики уже получены, запрос не роняем).
     */
    private long modelSizeBytes(String name) {
        if (name == null || name.isBlank()) {
            return 0L;
        }
        try {
            return models.listLocalModels().stream()
                    .filter(item -> name.equals(item.name()))
                    .mapToLong(ModelSwitchService.LocalModel::sizeBytes)
                    .findFirst()
                    .orElse(0L);
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /** Расход токенов и скорость; поля могут быть {@code null}, если провайдер их не дал. */
    private static Map<String, Object> usage(Usage usage) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("promptTokens", usage == null ? null : usage.promptTokens());
        payload.put("completionTokens", usage == null ? null : usage.completionTokens());
        payload.put("durationMs", usage == null ? null : usage.durationMs());
        payload.put("tokensPerSecond", usage == null ? null : usage.tokensPerSecond());
        return payload;
    }

    /** Имя модели из порта: запасной вариант, если метрики его не сообщили. */
    private String modelId() {
        try {
            return model.descriptor().id();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    /**
     * Тело измерительного запроса.
     *
     * @param prompt    текст единственного сообщения роли {@code user}
     * @param numCtx    окно контекста; {@code null} — текущее у порта
     * @param maxTokens предел ответа; {@code null} — 128
     */
    public record ProbeRequest(String prompt, Integer numCtx, Integer maxTokens) {
    }
}
