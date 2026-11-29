package ru.pyshkov.huginn.web;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.catalog.ToolBinding;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.mcp.McpServerRegistry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/mcp")
public class McpController {

    private final McpServerRegistry registry;
    private final ToolCatalog catalog;

    public McpController(McpServerRegistry registry, ToolCatalog catalog) {
        this.registry = registry;
        this.catalog = catalog;
    }

    @GetMapping("/servers")
    public Map<String, Object> servers() {
        Map<String, Object> result = new LinkedHashMap<>();
        List<McpServerRegistry.ServerStatus> statuses = registry.statuses();
        result.put("servers", statuses);
        result.put("toolCount", registry.tools().size());
        long connected = statuses.stream()
                .filter(status -> "connected".equals(status.state()))
                .count();
        result.put("connected", connected);
        return result;
    }

    @PostMapping("/{name}/reconnect")
    public ResponseEntity<Map<String, Object>> reconnect(@PathVariable("name") String name) {
        if (!registry.hasServer(name)) {
            return ResponseEntity.status(404)
                    .body(Map.of("error", "MCP-сервер не найден: " + name));
        }
        boolean connected = registry.reconnect(name);
        catalog.refreshMcp(registry.tools().stream()
                .map(tool -> ToolBinding.mcp(tool.adapter(), tool.server()))
                .toList());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("connected", connected);
        body.put("error", connected ? "" : registry.statuses().stream()
                .filter(status -> status.name().equals(name))
                .map(McpServerRegistry.ServerStatus::error)
                .findFirst().orElse(""));
        return ResponseEntity.ok(body);
    }
}
