package ru.pyshkov.huginn.mcp.monitor;

import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Контракт трёх инструментов монитора: имена, описания и JSON Schema. */
public final class MonitorSchemas {

    private MonitorSchemas() {
    }

    public static McpSchema.Tool collect() {
        Map<String, Object> pair = new LinkedHashMap<>();
        pair.put("type", "string");
        pair.put("description", "Валютная пара, например ETHUSD или ETH/USD");
        pair.put("pattern", "^[A-Za-z0-9/-]{5,20}$");
        pair.put("default", "ETHUSD");

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", Map.of("pair", pair));
        schema.put("additionalProperties", false);

        return McpSchema.Tool.builder()
                .name(MonitorTools.COLLECT)
                .description("Получить текущую котировку Kraken: последняя цена, объём "
                        + "и число сделок за 24 часа. Ключ не нужен.")
                .inputSchema(schema)
                .build();
    }

    public static McpSchema.Tool save() {
        Map<String, Object> quote = new LinkedHashMap<>();
        quote.put("type", "object");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("pair", string("Пара, например ETHUSD"));
        properties.put("last", string("Последняя цена строкой, как пришла"));
        properties.put("volume24h", string("Объём за 24 часа"));
        properties.put("trades24h", Map.of("type", "integer",
                "description", "Число сделок за 24 часа"));
        properties.put("retrievedAt", string("Время замера, ISO-8601 UTC"));
        quote.put("properties", properties);
        quote.put("required", List.of("pair", "last", "retrievedAt"));
        quote.put("additionalProperties", false);

        Map<String, Object> scheduleId = string("Идентификатор задачи планировщика");
        scheduleId.put("minLength", 1);
        scheduleId.put("maxLength", 100);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        Map<String, Object> propertiesRoot = new LinkedHashMap<>();
        propertiesRoot.put("scheduleId", scheduleId);
        propertiesRoot.put("quote", quote);
        schema.put("properties", propertiesRoot);
        schema.put("required", List.of("scheduleId", "quote"));
        schema.put("additionalProperties", false);

        return McpSchema.Tool.builder()
                .name(MonitorTools.SAVE)
                .description("Сохранить замер в SQLite монитора. Повтор с тем же временем "
                        + "не создаёт дубликат; возвращает общее число замеров задачи.")
                .inputSchema(schema)
                .build();
    }

    public static McpSchema.Tool read() {
        Map<String, Object> scheduleId = string("Идентификатор задачи планировщика");
        scheduleId.put("minLength", 1);
        scheduleId.put("maxLength", 100);
        Map<String, Object> from = string("Начало периода, ISO-8601; по умолчанию с начала");
        from.put("format", "date-time");
        Map<String, Object> to = string("Конец периода, ISO-8601; по умолчанию сейчас");
        to.put("format", "date-time");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("scheduleId", scheduleId);
        properties.put("from", from);
        properties.put("to", to);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("scheduleId"));
        schema.put("additionalProperties", false);

        return McpSchema.Tool.builder()
                .name(MonitorTools.READ)
                .description("Прочитать накопленное за период: число замеров, минимум, "
                        + "максимум, среднее, первый и последний замер.")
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
