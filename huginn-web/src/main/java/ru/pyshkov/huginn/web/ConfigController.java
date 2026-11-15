package ru.pyshkov.huginn.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.tool.ToolRegistry;
import ru.pyshkov.huginn.core.AgentSettings;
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
    private final AgentSettings settings;
    private final java.math.BigDecimal usdRub;

    public ConfigController(ModelPort model, ToolRegistry tools, AgentSettings settings,
                            @Value("${huginn.usd-rub:82.14}") java.math.BigDecimal usdRub) {
        this.model = model;
        this.tools = tools;
        this.settings = settings;
        this.usdRub = usdRub;
    }

    @GetMapping("/config")
    public Map<String, Object> config() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("model", model.descriptor().id());
        result.put("label", model.descriptor().label());
        result.put("mode", model.descriptor().mode());
        result.put("contextLimit", model.descriptor().contextLimit());
        result.put("capabilities", model.descriptor().capabilities());
        result.put("windowSize", settings.windowSize());
        result.put("pricing", model.descriptor().pricing());
        result.put("usdRub", usdRub);
        return result;
    }

    @GetMapping("/tools")
    public List<ToolSpec> tools() {
        return tools.specs();
    }
}
