package ru.pyshkov.huginn.core;

import com.fasterxml.jackson.databind.JsonNode;

public interface ToolPort {
    ToolSpec spec();
    ToolResult execute(JsonNode arguments, ToolContext context);
}
