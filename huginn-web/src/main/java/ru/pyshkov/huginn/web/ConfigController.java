package ru.pyshkov.huginn.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.tool.ToolRegistry;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.ToolSpec;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class ConfigController {

    private final ModelPort model;
    private final ToolRegistry tools;

    public ConfigController(ModelPort model, ToolRegistry tools) {
        this.model = model;
        this.tools = tools;
    }

    @GetMapping("/config")
    public Map<String, Object> config() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("model", model.descriptor().id());
        result.put("label", model.descriptor().label());
        result.put("mode", model.descriptor().mode());
        result.put("contextLimit", model.descriptor().contextLimit());
        result.put("capabilities", model.descriptor().capabilities());
        return result;
    }

    @GetMapping("/tools")
    public List<ToolSpec> tools() {
        return tools.specs();
    }
}
