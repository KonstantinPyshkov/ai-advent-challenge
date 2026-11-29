package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.catalog.ToolBinding;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.model.RecordingModelPort;
import ru.pyshkov.huginn.core.ConversationStore;

import java.util.LinkedHashMap;
import java.util.Map;

/** Каталог инструментов и тело последнего запроса к модели. */
@RestController
@RequestMapping("/api")
public class ToolsController {

    private final ToolCatalog catalog;
    private final RecordingModelPort recorder;
    private final ConversationStore store;
    private final int displayContextLimit;

    public ToolsController(ToolCatalog catalog, RecordingModelPort recorder,
                           ConversationStore store,
                           @Value("${huginn.display-context-limit:0}") int displayContextLimit) {
        this.catalog = catalog;
        this.recorder = recorder;
        this.store = store;
        this.displayContextLimit = Math.max(0, displayContextLimit);
    }

    @GetMapping("/tool-sources")
    public Map<String, Object> tools() {
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        for (ToolBinding binding : catalog.bindings()) {
            sources.put(binding.name(), binding.source());
        }
        result.put("sources", sources);
        result.put("mcpTools", catalog.bindings().stream()
                .filter(binding -> binding.kind() == ru.pyshkov.huginn.agent.catalog.ToolKind.MCP)
                .count());
        return result;
    }

    /** Из чего состоит контекст последнего запроса: система, инструменты, сообщения. */
    @GetMapping("/sessions/{id}/context")
    public ResponseEntity<Map<String, Object>> context(@PathVariable("id") String id) {
        if (store.find(id).isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Сессия не найдена: " + id));
        }
        JsonNode request = recorder.last();
        int systemChars = 0;
        int toolsChars = 0;
        int messagesChars = 0;
        int toolCount = 0;
        int messageCount = 0;
        if (request != null) {
            for (JsonNode tool : request.path("tools")) {
                toolsChars += 24 + textLength(tool.path("description"))
                        + tool.path("parameters").toString().length();
                toolCount++;
            }
            for (JsonNode message : request.path("messages")) {
                int length = 16 + textLength(message.path("content"));
                messageCount++;
                if ("SYSTEM".equals(message.path("role").asText())) {
                    systemChars += length;
                } else {
                    messagesChars += length;
                }
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("systemTokens", estimate(systemChars));
        result.put("toolsTokens", estimate(toolsChars));
        result.put("messagesTokens", estimate(messagesChars));
        result.put("totalTokens", estimate(systemChars + toolsChars + messagesChars));
        result.put("toolCount", toolCount);
        result.put("messageCount", messageCount);
        result.put("contextLimit", displayContextLimit);
        return ResponseEntity.ok(result);
    }

    private static int textLength(JsonNode node) {
        return node == null || node.isMissingNode() ? 0 : node.asText("").length();
    }

    private static int estimate(int chars) {
        return (int) Math.ceil(chars / 3.0);
    }

    @GetMapping("/sessions/{id}/requests/last")
    public ResponseEntity<Map<String, Object>> lastRequest(@PathVariable("id") String id) {
        if (store.find(id).isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Сессия не найдена: " + id));
        }
        var last = recorder.last();
        if (last == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Запросов ещё не было"));
        }
        return ResponseEntity.ok(Map.of("request", last));
    }
}
