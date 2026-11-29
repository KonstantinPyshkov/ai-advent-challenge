package ru.pyshkov.huginn.agent.jobs;

import ru.pyshkov.huginn.core.ToolResult;

import java.util.Map;

/** Вызов MCP-инструмента по имени: граница между планировщиком и каталогом. */
public interface ToolCaller {

    ToolResult call(String name, Map<String, Object> arguments);
}
