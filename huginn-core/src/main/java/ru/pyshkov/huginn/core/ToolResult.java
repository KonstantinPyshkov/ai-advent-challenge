package ru.pyshkov.huginn.core;

public record ToolResult(
        String toolCallId,
        String toolName,
        String content,
        boolean error
) {
}
