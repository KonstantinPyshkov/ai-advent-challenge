package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.pyshkov.huginn.agent.AgentService;
import ru.pyshkov.huginn.core.AgentEvent;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/api")
public class ChatController {

    private final AgentService service;
    private final ExecutorService executor;
    private final ObjectMapper json;

    public ChatController(AgentService service, ExecutorService executor, ObjectMapper json) {
        this.service = service;
        this.executor = executor;
        this.json = json;
    }

    @PostMapping(value = "/sessions/{id}/messages",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter send(@PathVariable("id") String id, @RequestBody MessageRequest request) {
        SseEmitter emitter = new SseEmitter(300_000L);
        AtomicBoolean errorSent = new AtomicBoolean(false);
        executor.submit(() -> {
            try {
                service.send(id, request.content(), event -> {
                    if (event instanceof AgentEvent.AgentError) {
                        errorSent.set(true);
                    }
                    send(emitter, event);
                });
                emitter.complete();
            } catch (RuntimeException e) {
                if (!errorSent.get()) {
                    send(emitter, new AgentEvent.AgentError(e.getMessage()));
                }
                emitter.complete();
            }
        });
        return emitter;
    }

    private void send(SseEmitter emitter, AgentEvent event) {
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            String name;
            switch (event) {
                case AgentEvent.TurnStarted started -> {
                    name = "turn_started";
                    data.put("sessionId", started.sessionId());
                }
                case AgentEvent.ReasoningDelta delta -> {
                    name = "reasoning";
                    data.put("text", delta.text());
                }
                case AgentEvent.ModelDelta delta -> {
                    name = "model_delta";
                    data.put("text", delta.text());
                }
                case AgentEvent.ToolCallRequested call -> {
                    name = "tool_call";
                    data.put("id", call.call().id());
                    data.put("name", call.call().name());
                    data.put("arguments", call.call().arguments());
                }
                case AgentEvent.ToolResultReady result -> {
                    name = "tool_result";
                    data.put("id", result.result().toolCallId());
                    data.put("name", result.result().toolName());
                    data.put("content", result.result().content());
                    data.put("error", result.result().error());
                }
                case AgentEvent.ContextWarning warning -> {
                    name = "context_warning";
                    data.put("estimatedTokens", warning.estimatedTokens());
                    data.put("limit", warning.limit());
                }
                case AgentEvent.SummaryUpdated summary -> {
                    name = "summary_updated";
                    data.put("from", summary.from());
                    data.put("through", summary.through());
                    data.put("summaryTokens", summary.summaryTokens());
                    data.put("summary", summary.summary());
                }
                case AgentEvent.SummaryWarning warning -> {
                    name = "summary_warning";
                    data.put("message", warning.message());
                }
                case AgentEvent.FactsUpdated facts -> {
                    name = "facts_updated";
                    data.put("count", facts.count());
                    data.put("facts", facts.facts());
                }
                case AgentEvent.FactsWarning warning -> {
                    name = "facts_warning";
                    data.put("message", warning.message());
                }
                case AgentEvent.AuxiliaryUsage aux -> {
                    name = "aux_usage";
                    data.put("purpose", aux.purpose());
                    data.put("promptTokens", aux.usage().promptTokens());
                    data.put("completionTokens", aux.usage().completionTokens());
                    data.put("totalTokens", aux.usage().totalTokens());
                }
                case AgentEvent.UsageUpdated usage -> {
                    name = "usage";
                    data.put("promptTokens", usage.usage().promptTokens());
                    data.put("completionTokens", usage.usage().completionTokens());
                    data.put("totalTokens", usage.usage().totalTokens());
                    data.put("durationMs", usage.usage().durationMs());
                    data.put("tokensPerSecond", usage.usage().tokensPerSecond());
                    data.put("cachedTokens", usage.usage().cachedTokens());
                    Integer prompt = usage.usage().promptTokens();
                    Integer cached = usage.usage().cachedTokens();
                    data.put("cacheHitPercent", prompt == null || prompt == 0 || cached == null
                            ? null : Math.round(1000.0 * cached / prompt) / 10.0);
                }
                case AgentEvent.PipelineUpdated updated -> {
                    name = "pipeline";
                    var state = updated.state();
                    data.put("processId", state.processId());
                    data.put("title", state.title());
                    data.put("state", state.state());
                    data.put("line", state.line());
                    List<Map<String, Object>> steps = new ArrayList<>();
                    for (var step : state.steps()) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("index", step.index());
                        item.put("tool", step.tool());
                        item.put("status", step.status());
                        item.put("canProceed", step.canProceed());
                        item.put("comment", step.comment());
                        item.put("durationMs", step.durationMs());
                        steps.add(item);
                    }
                    data.put("steps", steps);
                }
                case AgentEvent.InvariantBlocked blocked -> {
                    name = "invariant_blocked";
                    data.put("titles", blocked.titles());
                    data.put("count", blocked.count());
                }
                case AgentEvent.MemoryChanged changed -> {
                    name = "memory_changed";
                    data.put("key", changed.key());
                    data.put("action", changed.action());
                    data.put("oldValue", changed.oldValue());
                    data.put("newValue", changed.newValue());
                }
                case AgentEvent.TurnFinished finished -> {
                    name = "final";
                    data.put("content", finished.content());
                }
                case AgentEvent.AgentError error -> {
                    name = "agent_error";
                    data.put("message", error.message());
                }
            }
            emitter.send(SseEmitter.event().name(name).data(json.writeValueAsString(data)));
        } catch (IOException e) {
            throw new RuntimeException("SSE client disconnected", e);
        }
    }

    public record MessageRequest(String content) {
    }
}
