package ru.pyshkov.huginn.mcp.pipeline;

import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Контракт трёх шагов цепочки: имена, описания и JSON Schema. */
public final class PipelineSchemas {

    private PipelineSchemas() {
    }

    public static McpSchema.Tool search() {
        Map<String, Object> topic = string("Тема поиска, 2–5 слов");
        topic.put("minLength", 1);
        topic.put("maxLength", PipelineTools.MAX_TOPIC);

        Map<String, Object> process = string("Имя процесса; подставляет приложение");
        process.put("pattern", PipelineTools.PROCESS_PATTERN);

        Map<String, Object> limit = new LinkedHashMap<>();
        limit.put("type", "integer");
        limit.put("description", "Лимит выдачи; задаёт процесс, передавать не нужно");
        limit.put("minimum", 1);
        limit.put("maximum", PipelineTools.MAX_LIMIT);

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("topic", topic);
        properties.put("process", process);
        properties.put("limit", limit);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("topic"));
        schema.put("additionalProperties", false);

        return McpSchema.Tool.builder()
                .name(PipelineTools.SEARCH)
                .description("Шаг 1: найти документы по теме. Возвращает stepId, status, "
                        + "canProceed и найденные документы; полные данные остаются в записи шага.")
                .inputSchema(schema)
                .build();
    }

    public static McpSchema.Tool summarize() {
        Map<String, Object> parent = string("Идентификатор предыдущего шага; подставляет приложение");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("parentStepId", parent);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("additionalProperties", false);

        return McpSchema.Tool.builder()
                .name(PipelineTools.SUMMARIZE)
                .description("Шаг 2: построить выжимку по документам предыдущего шага. "
                        + "Данные читаются по parentStepId, тексты передавать не нужно.")
                .inputSchema(schema)
                .build();
    }

    public static McpSchema.Tool save() {
        Map<String, Object> parent = string("Идентификатор предыдущего шага; подставляет приложение");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("parentStepId", parent);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("additionalProperties", false);

        return McpSchema.Tool.builder()
                .name(PipelineTools.SAVE)
                .description("Шаг 3: сохранить выжимку предыдущего шага в файл. "
                        + "Данные читаются по parentStepId.")
                .inputSchema(schema)
                .build();
    }

    private static Map<String, Object> string(String description) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "string");
        field.put("description", description);
        return field;
    }
}
