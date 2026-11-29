package ru.pyshkov.huginn.mcp;

import io.modelcontextprotocol.json.schema.JsonSchemaValidator;

import java.util.Map;

/** Валидатор схем отключён: аргументы всё равно проверяет сам MCP-сервер. */
public final class NoopSchemaValidator implements JsonSchemaValidator {

    @Override
    public ValidationResponse validate(Map<String, Object> schema, Object structuredContent) {
        return ValidationResponse.asValid(null);
    }
}
