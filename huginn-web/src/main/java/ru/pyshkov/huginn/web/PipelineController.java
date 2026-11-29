package ru.pyshkov.huginn.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.pipeline.PipelineConfig;
import ru.pyshkov.huginn.agent.pipeline.PipelineDefinition;
import ru.pyshkov.huginn.agent.pipeline.PipelineStep;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Процессы цепочки из конфигурации: нужны UI для отрисовки блока. */
@RestController
@RequestMapping("/api")
public class PipelineController {

    private final PipelineConfig config;

    public PipelineController(PipelineConfig config) {
        this.config = config;
    }

    @GetMapping("/pipelines")
    public Map<String, Object> pipelines() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("default", config.defaultId());
        List<Map<String, Object>> processes = new ArrayList<>();
        for (PipelineDefinition definition : config.processes()) {
            Map<String, Object> process = new LinkedHashMap<>();
            process.put("id", definition.id());
            process.put("title", definition.title());
            process.put("server", definition.server());
            List<Map<String, Object>> steps = new ArrayList<>();
            for (PipelineStep step : definition.steps()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("index", step.index());
                item.put("tool", step.tool());
                steps.add(item);
            }
            process.put("steps", steps);
            processes.add(process);
        }
        result.put("processes", processes);
        return result;
    }
}
