package ru.pyshkov.huginn.agent.catalog;

import ru.pyshkov.huginn.core.ToolPort;

/** Инструмент вместе с его происхождением. */
public record ToolBinding(String name, ToolKind kind, String source, ToolPort tool) {

    public ToolBinding {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Имя инструмента пустое");
        }
        if (kind == null) {
            throw new IllegalArgumentException("Не задан тип инструмента: " + name);
        }
        if (tool == null) {
            throw new IllegalArgumentException("Не задана реализация инструмента: " + name);
        }
    }

    public static ToolBinding local(ToolPort tool) {
        return new ToolBinding(tool.spec().name(), ToolKind.LOCAL, "local", tool);
    }

    public static ToolBinding task(ToolPort tool) {
        return new ToolBinding(tool.spec().name(), ToolKind.TASK, "local", tool);
    }

    public static ToolBinding mcp(ToolPort tool, String server) {
        return new ToolBinding(tool.spec().name(), ToolKind.MCP, server, tool);
    }
}
