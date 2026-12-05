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
import ru.pyshkov.huginn.agent.rag.RagPromptBuilder;
import ru.pyshkov.huginn.agent.rag.RagService;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;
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
    private final RagRuntime rag;
    private final ExecutorService executor;
    private final ObjectMapper json;

    public ChatController(AgentService service, RagRuntime rag, ExecutorService executor,
                          ObjectMapper json) {
        this.service = service;
        this.rag = rag;
        this.executor = executor;
        this.json = json;
    }

    @PostMapping(value = "/sessions/{id}/messages",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter send(@PathVariable("id") String id, @RequestBody MessageRequest request) {
        SseEmitter emitter = new SseEmitter(300_000L);
        AtomicBoolean errorSent = new AtomicBoolean(false);
        String content = request == null ? null : request.content();
        boolean withRag = request != null && Boolean.TRUE.equals(request.rag());
        executor.submit(() -> {
            try {
                if (withRag) {
                    String block = ragBlock(emitter, content);
                    if (block == null) {
                        // rag_error уже отправлен: без RAG не отвечаем.
                        emitter.complete();
                        return;
                    }
                    service.send(id, content, block, event -> {
                        if (event instanceof AgentEvent.AgentError) {
                            errorSent.set(true);
                        }
                        send(emitter, event);
                    });
                } else {
                    service.send(id, content, event -> {
                        if (event instanceof AgentEvent.AgentError) {
                            errorSent.set(true);
                        }
                        send(emitter, event);
                    });
                }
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

    /**
     * Ищет фрагменты и отправляет {@code rag_context}.
     *
     * @return системный блок для агента или {@code null}, если отправлен
     *         {@code rag_error} и отвечать без RAG нельзя
     */
    private String ragBlock(SseEmitter emitter, String content) {
        RagService retriever = rag.service();
        if (retriever == null) {
            RagConfig config = rag.config();
            String reason = config == null ? null : config.disabledReason();
            emit(emitter, "rag_error", Map.of("message", "RAG недоступен: "
                    + (reason == null || reason.isBlank() ? "конфигурация не загружена" : reason)));
            return null;
        }
        List<ScoredChunk> chunks;
        try {
            chunks = retriever.retrieve(content);
        } catch (RuntimeException e) {
            emit(emitter, "rag_error", Map.of("message",
                    "RAG-поиск не удался: " + message(e)));
            return null;
        }
        List<Map<String, Object>> items = new ArrayList<>(chunks.size());
        for (ScoredChunk chunk : chunks) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("chunkId", chunk.chunkId());
            item.put("title", chunk.title());
            item.put("section", chunk.section());
            item.put("source", chunk.source());
            item.put("score", chunk.score());
            items.add(item);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mode", "rag");
        payload.put("chunks", items);
        emit(emitter, "rag_context", payload);
        return new RagPromptBuilder().withContext(chunks);
    }

    private void emit(SseEmitter emitter, String name, Object payload) {
        try {
            emitter.send(SseEmitter.event().name(name).data(json.writeValueAsString(payload)));
        } catch (IOException e) {
            throw new RuntimeException("SSE client disconnected", e);
        }
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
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

    /**
     * Запрос сообщения.
     *
     * @param content текст сообщения
     * @param rag     использовать ли RAG; {@code null} и {@code false} — без RAG
     */
    public record MessageRequest(String content, Boolean rag) {
    }
}
