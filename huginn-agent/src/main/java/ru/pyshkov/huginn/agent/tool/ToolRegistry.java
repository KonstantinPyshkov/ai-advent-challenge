package ru.pyshkov.huginn.agent.tool;

import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolSpec;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class ToolRegistry {

    private final Map<String, ToolPort> tools = new LinkedHashMap<>();

    public ToolRegistry(List<ToolPort> tools) {
        for (ToolPort tool : tools) {
            ToolPort previous = this.tools.put(tool.spec().name(), tool);
            if (previous != null) {
                throw new IllegalArgumentException("Дублирующийся инструмент: "
                        + tool.spec().name());
            }
        }
    }

    public Optional<ToolPort> find(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    public List<ToolPort> ports() {
        return List.copyOf(tools.values());
    }

    public List<ToolSpec> specs() {
        return tools.values().stream().map(ToolPort::spec).toList();
    }
}
