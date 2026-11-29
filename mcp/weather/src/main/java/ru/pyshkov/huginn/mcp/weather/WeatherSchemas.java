package ru.pyshkov.huginn.mcp.weather;

import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Контракт инструмента: имя, описание и JSON Schema входных параметров. */
public final class WeatherSchemas {

    private WeatherSchemas() {
    }

    public static McpSchema.Tool weatherForecast() {
        Map<String, Object> city = new LinkedHashMap<>();
        city.put("type", "string");
        city.put("description", "Город на русском или английском, например: Саранск");
        city.put("minLength", 1);

        Map<String, Object> days = new LinkedHashMap<>();
        days.put("type", "integer");
        days.put("description", "Сколько дней прогноза: от 1 до 7");
        days.put("minimum", 1);
        days.put("maximum", 7);
        days.put("default", 3);

        Map<String, Object> units = new LinkedHashMap<>();
        units.put("type", "string");
        units.put("description", "Единицы температуры");
        units.put("enum", List.of("celsius", "fahrenheit"));
        units.put("default", "celsius");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("city", city);
        properties.put("days", days);
        properties.put("units", units);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("city"));
        schema.put("additionalProperties", false);

        return McpSchema.Tool.builder()
                .name(WeatherTool.NAME)
                .description("Прогноз погоды по городу на 1–7 дней: даты, минимальная "
                        + "и максимальная температура, вероятность осадков. Данные Open-Meteo.")
                .inputSchema(schema)
                .build();
    }
}
