package ru.pyshkov.huginn.agent.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Процессы цепочки из {@code config/pipelines.json}. Битый конфиг выключает
 * цепочку, приложение продолжает работать.
 */
public record PipelineConfig(String defaultId, List<PipelineDefinition> processes) {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ID = "[a-z0-9-]{1,32}";

    public PipelineConfig {
        processes = processes == null ? List.of() : List.copyOf(processes);
    }

    public static PipelineConfig load(Path path) {
        try {
            JsonNode root = JSON.readTree(path.toFile());
            String defaultId = root.path("default").asText("");
            List<PipelineDefinition> processes = new ArrayList<>();
            for (JsonNode node : root.path("processes")) {
                PipelineDefinition definition = definition(node);
                if (definition != null) {
                    processes.add(definition);
                }
            }
            return new PipelineConfig(defaultId, processes);
        } catch (IOException | RuntimeException e) {
            System.err.println("Процесс цепочки не прочитан: " + e.getMessage());
            return new PipelineConfig("", List.of());
        }
    }

    public PipelineDefinition defaultProcess() {
        if (processes.isEmpty()) {
            return PipelineDefinition.EMPTY;
        }
        for (PipelineDefinition process : processes) {
            if (process.id().equals(defaultId)) {
                return process;
            }
        }
        return processes.get(0);
    }

    private static PipelineDefinition definition(JsonNode node) {
        String id = node.path("id").asText("");
        String title = node.path("title").asText("");
        String server = node.path("server").asText("");
        if (!id.matches(ID) || title.isBlank() || title.length() > 80 || server.isBlank()) {
            System.err.println("Процесс цепочки пропущен: неверные id/title/server");
            return null;
        }
        List<PipelineStep> steps = new ArrayList<>();
        Set<String> tools = new HashSet<>();
        int index = 0;
        for (JsonNode step : node.path("steps")) {
            String tool = step.path("tool").asText("");
            if (tool.isBlank() || !tools.add(tool)) {
                System.err.println("Процесс " + id + " пропущен: пустой или повторный инструмент");
                return null;
            }
            Map<String, Object> args = new LinkedHashMap<>();
            if (step.path("args").isObject()) {
                step.path("args").fields().forEachRemaining(entry ->
                        args.put(entry.getKey(), JSON.convertValue(entry.getValue(), Object.class)));
            }
            steps.add(new PipelineStep(index++, tool, args));
        }
        if (steps.isEmpty()) {
            System.err.println("Процесс " + id + " пропущен: нет шагов");
            return null;
        }
        return new PipelineDefinition(id, title, server, steps);
    }
}
