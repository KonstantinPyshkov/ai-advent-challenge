package ru.pyshkov.huginn.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Читает {@code config/mcp-servers.json}. */
public final class McpServersLoader {

    private static final ObjectMapper JSON = new ObjectMapper();

    private McpServersLoader() {
    }

    public static List<McpServerConfig> load(Path path) {
        if (path == null || !Files.exists(path)) {
            return List.of();
        }
        try {
            Root root = JSON.readValue(path.toFile(), Root.class);
            return root == null || root.servers() == null ? List.of() : List.copyOf(root.servers());
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException("Некорректный конфиг MCP: " + path, e);
        }
    }

    record Root(List<McpServerConfig> servers) {
    }
}
