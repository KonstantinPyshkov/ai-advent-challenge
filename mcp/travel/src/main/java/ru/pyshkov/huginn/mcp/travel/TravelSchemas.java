package ru.pyshkov.huginn.mcp.travel;

import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Контракт двух инструментов поездок: имена, описания и JSON Schema. */
public final class TravelSchemas {

    private TravelSchemas() {
    }

    public static McpSchema.Tool routeDistance() {
        Map<String, Object> from = string("Город отправления, например Саранск");
        Map<String, Object> to = string("Город назначения, например Сочи");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("from", from);
        properties.put("to", to);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("from", "to"));
        schema.put("additionalProperties", false);

        return McpSchema.Tool.builder()
                .name(TravelTools.ROUTE)
                .description("Расстояние и время в пути между городами по каталогу "
                        + "маршрутов. Возвращает километры, часы и дорогу.")
                .inputSchema(schema)
                .build();
    }

    public static McpSchema.Tool pastTrips() {
        Map<String, Object> destination = string("Город назначения, по умолчанию Сочи");
        destination.put("default", "Сочи");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("destination", destination);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("additionalProperties", false);

        return McpSchema.Tool.builder()
                .name(TravelTools.PAST)
                .description("Прошлые поездки в город: годы, расстояние, бензин, "
                        + "проживание, питание, итог и средний итог.")
                .inputSchema(schema)
                .build();
    }

    private static Map<String, Object> string(String description) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "string");
        field.put("description", description);
        field.put("minLength", 1);
        return field;
    }
}
