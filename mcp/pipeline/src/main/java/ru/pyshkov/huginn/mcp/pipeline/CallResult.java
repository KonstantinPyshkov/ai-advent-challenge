package ru.pyshkov.huginn.mcp.pipeline;

/** Результат шага: текст ответа и признак ошибки для MCP. */
public record CallResult(String text, boolean error) {
}
