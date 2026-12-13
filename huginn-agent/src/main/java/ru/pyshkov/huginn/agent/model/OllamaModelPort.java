package ru.pyshkov.huginn.agent.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.ProviderOptions;
import ru.pyshkov.huginn.core.ToolCall;
import ru.pyshkov.huginn.core.ToolSpec;
import ru.pyshkov.huginn.core.Usage;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Ollama adapter with NDJSON streaming for thinking/content/tool calls.
 * Отказы классифицируются кодом {@link ModelFailureCode} и отдаются
 * человеческим текстом.
 */
public final class OllamaModelPort implements ModelPort {

    /** Текст отказа: HTTP таймаут. */
    private static final String TIMEOUT_TEXT = "Модель не ответила за отведённое время.";
    /** Текст отказа: обрыв потока NDJSON. */
    private static final String STREAM_BROKEN_TEXT =
            "Генерация прервана: соединение с моделью потеряно.";
    /** Текст отказа: не хватило памяти. */
    private static final String OUT_OF_MEMORY_TEXT =
            "Модель не запустилась: не хватило памяти. Освободите память или выберите "
                    + "модель меньше.";

    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final String baseUrl;
    private final String model;
    private final Duration timeout;
    private final boolean think;
    private final int contextLimit;
    private final int numCtx;

    public OllamaModelPort(String baseUrl, String model, Duration timeout, boolean think,
                           int contextLimit, int numCtx) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.model = model;
        this.timeout = timeout;
        this.think = think;
        this.contextLimit = contextLimit;
        this.numCtx = numCtx;
    }

    @Override
    public ModelDescriptor descriptor() {
        return new ModelDescriptor(
                model,
                "ollama",
                model,
                Mode.LOCAL,
                new ModelCapabilities(true, true, true, false, false, true),
                contextLimit,
                null
        );
    }

    @Override
    public ChatResult chat(ChatCommand command) {
        return chat(command, event -> {
        });
    }

    @Override
    public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
        long started = System.nanoTime();
        HttpRequest request;
        try {
            ObjectNode body = requestBody(command);
            request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/chat"))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            JSON.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
        } catch (IOException e) {
            throw new ModelException("Не удалось собрать запрос к модели: " + e.getMessage(),
                    ModelFailureCode.MODEL_ERROR, e);
        }

        long sentAt = System.nanoTime();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpConnectTimeoutException e) {
            throw unreachable(e);
        } catch (HttpTimeoutException e) {
            throw new ModelException(TIMEOUT_TEXT, ModelFailureCode.TIMEOUT, e);
        } catch (IOException e) {
            throw unreachable(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelException(STREAM_BROKEN_TEXT, ModelFailureCode.STREAM_BROKEN, e);
        }

        if (response.statusCode() != 200) {
            String error;
            try {
                error = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new ModelException(unreachableText(),
                        ModelFailureCode.UNREACHABLE, e);
            }
            throw failure(response.statusCode(), error);
        }

        StringBuilder content = new StringBuilder();
        Map<String, ToolCall> toolCalls = new LinkedHashMap<>();
        boolean done = false;
        int promptTokens = 0;
        int completionTokens = 0;
        String doneReason = "";
        long loadNs = 0;
        long promptEvalNs = 0;
        long evalNs = 0;
        long totalNs = 0;
        long firstTokenNs = -1;
        String responseModel = model;
        int effectiveNumCtx = effectiveNumCtx(command);
        ProviderOptions options = command.options();
        String requestedKeepAlive = options == null ? null : options.keepAlive();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode root = JSON.readTree(line);
                JsonNode message = root.path("message");

                String thinking = message.path("thinking").asText("");
                if (!thinking.isBlank()) {
                    events.accept(new AgentEvent.ReasoningDelta(thinking));
                }

                String delta = message.path("content").asText("");
                if (!delta.isBlank()) {
                    if (firstTokenNs < 0) {
                        firstTokenNs = System.nanoTime();
                    }
                    content.append(delta);
                    events.accept(new AgentEvent.ModelDelta(delta));
                }

                collectToolCalls(message.path("tool_calls"), toolCalls);

                promptTokens = root.path("prompt_eval_count").asInt(promptTokens);
                completionTokens = root.path("eval_count").asInt(completionTokens);
                if (root.hasNonNull("load_duration")) {
                    loadNs = root.path("load_duration").asLong(loadNs);
                }
                if (root.hasNonNull("prompt_eval_duration")) {
                    promptEvalNs = root.path("prompt_eval_duration").asLong(promptEvalNs);
                }
                if (root.hasNonNull("eval_duration")) {
                    evalNs = root.path("eval_duration").asLong(evalNs);
                }
                if (root.hasNonNull("total_duration")) {
                    totalNs = root.path("total_duration").asLong(totalNs);
                }
                String chunkModel = root.path("model").asText("");
                if (!chunkModel.isBlank()) {
                    responseModel = chunkModel;
                }
                if (root.path("done").asBoolean(false)) {
                    doneReason = root.path("done_reason").asText("");
                    done = true;
                    break;
                }
            }
        } catch (IOException e) {
            if (e instanceof HttpTimeoutException) {
                throw new ModelException(TIMEOUT_TEXT, ModelFailureCode.TIMEOUT, e);
            }
            throw new ModelException(STREAM_BROKEN_TEXT, ModelFailureCode.STREAM_BROKEN, e);
        }

        if (!done) {
            // Чистый EOF без done:true — поток оборвался, ответ неполный.
            throw new ModelException(STREAM_BROKEN_TEXT, ModelFailureCode.STREAM_BROKEN);
        }

        long durationMs = (System.nanoTime() - started) / 1_000_000;
        long firstTokenMs = firstTokenNs < 0
                ? 0
                : Math.max(1, (firstTokenNs - sentAt) / 1_000_000);
        ModelMetrics metrics = new ModelMetrics(
                nanosToMillis(loadNs),
                nanosToMillis(promptEvalNs),
                nanosToMillis(evalNs),
                nanosToMillis(totalNs),
                firstTokenMs,
                promptTokens,
                completionTokens,
                effectiveNumCtx,
                responseModel,
                requestedKeepAlive,
                0);
        Usage usage = new Usage(promptTokens, completionTokens, null, durationMs, metrics);
        events.accept(new AgentEvent.UsageUpdated(usage));

        return new ChatResult(
                content.toString(),
                new ArrayList<>(toolCalls.values()),
                doneReason,
                usage,
                metrics
        );
    }

    private ObjectNode requestBody(ChatCommand command) {
        ObjectNode body = JSON.createObjectNode();
        body.put("model", model);
        body.put("stream", true);
        body.put("think", think && !"summary".equals(command.purpose()) && !"facts".equals(command.purpose()));
        if (command.options() != null && command.options().json()) {
            body.put("format", "json");
        }

        ArrayNode messages = body.putArray("messages");
        for (AgentMessage message : command.messages()) {
            ObjectNode node = messages.addObject();
            node.put("role", role(message));
            node.put("content", message.content() == null ? "" : message.content());
            if (message.role() == ru.pyshkov.huginn.core.Role.TOOL
                    && message.toolName() != null && !message.toolName().isBlank()) {
                node.put("tool_name", message.toolName());
            }
            if (!message.toolCalls().isEmpty()) {
                ArrayNode calls = node.putArray("tool_calls");
                for (ToolCall call : message.toolCalls()) {
                    ObjectNode c = calls.addObject();
                    c.put("id", call.id());
                    ObjectNode fn = c.putObject("function");
                    fn.put("name", call.name());
                    fn.set("arguments", call.arguments() == null
                            ? JSON.createObjectNode() : call.arguments());
                }
            }
        }

        if (!command.tools().isEmpty()) {
            ArrayNode tools = body.putArray("tools");
            for (ToolSpec spec : command.tools()) {
                ObjectNode tool = tools.addObject();
                tool.put("type", "function");
                ObjectNode fn = tool.putObject("function");
                fn.put("name", spec.name());
                fn.put("description", spec.description());
                fn.set("parameters", spec.parameters());
            }
        }

        ObjectNode options = body.putObject("options");
        options.put("temperature", command.temperature());
        options.put("num_predict", command.maxTokens());
        options.put("num_ctx", effectiveNumCtx(command));
        ProviderOptions requested = command.options();
        if (requested != null && requested.keepAlive() != null
                && !requested.keepAlive().isBlank()) {
            body.put("keep_alive", requested.keepAlive());
        }
        return body;
    }

    /** Запрос может переопределить num_ctx порта; иначе действует значение по умолчанию. */
    private int effectiveNumCtx(ChatCommand command) {
        ProviderOptions requested = command.options();
        return requested != null && requested.numCtx() != null
                ? requested.numCtx() : numCtx;
    }

    /** Отказ соединения: Ollama не отвечает по адресу порта. */
    private ModelException unreachable(IOException cause) {
        return new ModelException(unreachableText(), ModelFailureCode.UNREACHABLE, cause);
    }

    private String unreachableText() {
        return "Модель не запустилась: Ollama недоступна по адресу " + baseUrl + ".";
    }

    private String modelNotFoundText() {
        return "Модель не запустилась: модель " + model + " не найдена в Ollama. "
                + "Загрузите её или выберите другую.";
    }

    /** Классификация HTTP-отказа по статусу и телу ответа Ollama. */
    private ModelException failure(int status, String body) {
        String flat = body == null ? "" : body.toLowerCase(Locale.ROOT);
        if (status == 404 || flat.contains("not found")) {
            return new ModelException(modelNotFoundText(), ModelFailureCode.MODEL_NOT_FOUND);
        }
        if (flat.contains("out of memory") || flat.contains("memory")
                || flat.contains("requires more")) {
            return new ModelException(OUT_OF_MEMORY_TEXT, ModelFailureCode.OUT_OF_MEMORY);
        }
        return new ModelException("Модель вернула ошибку: HTTP " + status + ": "
                + abbreviate(body == null ? "" : body), ModelFailureCode.MODEL_ERROR);
    }

    private static long nanosToMillis(long nanos) {
        return nanos <= 0 ? 0 : nanos / 1_000_000;
    }

    private static void collectToolCalls(JsonNode calls, Map<String, ToolCall> target) {
        if (!calls.isArray()) {
            return;
        }
        int index = 0;
        for (JsonNode call : calls) {
            JsonNode fn = call.path("function");
            String name = fn.path("name").asText("");
            if (name.isBlank()) {
                continue;
            }
            String id = call.path("id").asText("call-" + index);
            JsonNode arguments = fn.path("arguments").isObject()
                    ? fn.path("arguments") : JSON.createObjectNode();
            target.put(id, new ToolCall(id, name, arguments));
            index++;
        }
    }

    private static String role(AgentMessage message) {
        return switch (message.role()) {
            case SYSTEM -> "system";
            case USER -> "user";
            case ASSISTANT -> "assistant";
            case TOOL -> "tool";
        };
    }

    private static String abbreviate(String body) {
        String flat = body.replaceAll("\\s+", " ").strip();
        return flat.length() <= 300 ? flat : flat.substring(0, 300) + "…";
    }
}
