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
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Pricing;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.ToolCall;
import ru.pyshkov.huginn.core.ToolSpec;
import ru.pyshkov.huginn.core.Usage;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** DeepSeek OpenAI-compatible adapter with streaming tool calls and usage. */
public final class DeepSeekModelPort implements ModelPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final Duration timeout;
    private final String reasoningEffort;

    public DeepSeekModelPort(String baseUrl, String model, String apiKey, Duration timeout) {
        this(baseUrl, model, apiKey, timeout, "low");
    }

    public DeepSeekModelPort(String baseUrl, String model, String apiKey, Duration timeout,
                             String reasoningEffort) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.model = model;
        this.apiKey = apiKey;
        this.timeout = timeout;
        this.reasoningEffort = reasoningEffort == null || reasoningEffort.isBlank()
                ? "low" : reasoningEffort;
    }

    @Override
    public ModelDescriptor descriptor() {
        Pricing pricing = switch (model) {
            case "deepseek-v4-pro" -> new Pricing(
                    new BigDecimal("0.66"), new BigDecimal("1.98"), "USD");
            default -> new Pricing(
                    new BigDecimal("0.15"), new BigDecimal("0.60"), "USD");
        };
        return new ModelDescriptor(
                model,
                "deepseek",
                model,
                Mode.API,
                new ModelCapabilities(true, true, true, true, true, true),
                null,
                pricing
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
        try {
            ObjectNode body = requestBody(command);
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(baseUrl + "/chat/completions"))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(
                            JSON.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<InputStream> response = http.send(
                    request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                String error = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
                throw new ModelException("DeepSeek HTTP " + response.statusCode()
                        + ": " + abbreviate(error));
            }

            StringBuilder content = new StringBuilder();
            Map<Integer, MutableCall> calls = new LinkedHashMap<>();
            int promptTokens = 0;
            int completionTokens = 0;
            int cachedTokens = 0;
            String finishReason = "";

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String payload = line.substring(5).strip();
                    if (payload.isEmpty() || "[DONE]".equals(payload)) {
                        continue;
                    }
                    JsonNode root = JSON.readTree(payload);
                    JsonNode choice = root.path("choices").path(0);
                    JsonNode delta = choice.path("delta");
                    String reasoning = delta.path("reasoning_content").asText("");
                    if (!reasoning.isEmpty()) {
                        events.accept(new AgentEvent.ReasoningDelta(reasoning));
                    }
                    String text = delta.path("content").asText("");
                    // Пробел может прийти отдельной дельтой: isBlank() его съедал.
                    if (!text.isEmpty()) {
                        content.append(text);
                        events.accept(new AgentEvent.ModelDelta(text));
                    }
                    collectCalls(delta.path("tool_calls"), calls);
                    String reason = choice.path("finish_reason").asText("");
                    if (!reason.isBlank()) {
                        finishReason = reason;
                    }
                    JsonNode usage = root.path("usage");
                    if (!usage.isMissingNode()) {
                        promptTokens = usage.path("prompt_tokens").asInt(promptTokens);
                        completionTokens = usage.path("completion_tokens").asInt(completionTokens);
                        cachedTokens = usage.path("prompt_cache_hit_tokens").asInt(cachedTokens);
                    }
                }
            }

            long durationMs = (System.nanoTime() - started) / 1_000_000;
            Usage usage = new Usage(promptTokens, completionTokens, cachedTokens, durationMs);
            events.accept(new AgentEvent.UsageUpdated(usage));

            List<ToolCall> toolCalls = new ArrayList<>();
            for (MutableCall call : calls.values()) {
                if (call.name == null || call.name.isBlank()) {
                    continue;
                }
                JsonNode arguments;
                try {
                    String raw = call.arguments.toString();
                    arguments = raw.isBlank() ? JSON.createObjectNode() : JSON.readTree(raw);
                } catch (Exception e) {
                    arguments = JSON.createObjectNode();
                }
                toolCalls.add(new ToolCall(call.id, call.name, arguments));
            }

            return new ChatResult(content.toString(), toolCalls, finishReason, usage);
        } catch (IOException e) {
            throw new ModelException("DeepSeek недоступен: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelException("Запрос к DeepSeek прерван", e);
        }
    }

    private ObjectNode requestBody(ChatCommand command) {
        ObjectNode body = JSON.createObjectNode();
        body.put("model", model);
        body.put("stream", true);
        body.put("temperature", command.temperature());
        if (command.options() != null && command.options().json()) {
            body.putObject("response_format").put("type", "json_object");
        }
        // Облачный ход Дня 30 тоже ограничен по токенам и без thinking:
        // иначе cloudMaxOutputTokens игнорируется и тратятся reasoning-токены.
        boolean limitedOutput = "summary".equals(command.purpose())
                || "hybrid-cloud".equals(command.purpose());
        if (limitedOutput) {
            body.put("max_tokens", command.maxTokens());
        }
        body.putObject("stream_options").put("include_usage", true);
        if (limitedOutput || "facts".equals(command.purpose())) {
            body.putObject("thinking").put("type", "disabled");
        } else {
            body.putObject("thinking").put("type", "enabled");
            body.put("reasoning_effort", reasoningEffort);
        }

        ArrayNode messages = body.putArray("messages");
        for (AgentMessage message : command.messages()) {
            ObjectNode node = messages.addObject();
            node.put("role", role(message));
            node.put("content", message.content() == null ? "" : message.content());
            if (message.role() == Role.TOOL) {
                node.put("tool_call_id", message.toolCallId());
            }
            if (!message.toolCalls().isEmpty()) {
                ArrayNode calls = node.putArray("tool_calls");
                for (ToolCall call : message.toolCalls()) {
                    ObjectNode c = calls.addObject();
                    c.put("id", call.id());
                    c.put("type", "function");
                    ObjectNode fn = c.putObject("function");
                    fn.put("name", call.name());
                    fn.put("arguments", call.arguments() == null
                            ? "{}" : call.arguments().toString());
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
        return body;
    }

    private static void collectCalls(JsonNode deltaCalls, Map<Integer, MutableCall> target) {
        if (!deltaCalls.isArray()) {
            return;
        }
        for (JsonNode call : deltaCalls) {
            int index = call.path("index").asInt(target.size());
            MutableCall targetCall = target.computeIfAbsent(index, i -> new MutableCall());
            if (call.hasNonNull("id")) {
                targetCall.id = call.path("id").asText();
            }
            JsonNode fn = call.path("function");
            if (fn.hasNonNull("name")) {
                targetCall.name = fn.path("name").asText();
            }
            if (fn.hasNonNull("arguments")) {
                targetCall.arguments.append(fn.path("arguments").asText());
            }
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

    private static String abbreviate(String text) {
        String flat = text.replaceAll("\\s+", " ").strip();
        return flat.length() <= 300 ? flat : flat.substring(0, 300) + "…";
    }

    private static final class MutableCall {
        private String id = "call-" + System.nanoTime();
        private String name;
        private final StringBuilder arguments = new StringBuilder();
    }
}
