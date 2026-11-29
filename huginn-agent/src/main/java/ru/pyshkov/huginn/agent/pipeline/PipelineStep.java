package ru.pyshkov.huginn.agent.pipeline;

import java.util.LinkedHashMap;
import java.util.Map;

/** Шаг процесса: инструмент и фиксированные аргументы, которые подставляет приложение. */
public record PipelineStep(int index, String tool, Map<String, Object> args) {

    public PipelineStep {
        args = args == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(args));
    }
}
