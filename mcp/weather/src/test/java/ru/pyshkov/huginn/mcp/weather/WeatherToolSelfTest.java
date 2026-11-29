package ru.pyshkov.huginn.mcp.weather;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class WeatherToolSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        schema();
        success();
        defaults();
        parameters();
        errors();
        System.out.println("WeatherToolSelfTest OK");
    }

    private static void schema() {
        McpSchema.Tool tool = WeatherSchemas.weatherForecast();
        require(WeatherTool.NAME.equals(tool.name()), "имя инструмента: " + tool.name());
        require(tool.description() != null && !tool.description().isBlank(),
                "описание инструмента пустое");
        Map<String, Object> schema = tool.inputSchema();
        require("object".equals(schema.get("type")), "тип схемы: " + schema.get("type"));
        require(List.of("city").equals(schema.get("required")),
                "required: " + schema.get("required"));
        require(Boolean.FALSE.equals(schema.get("additionalProperties")),
                "additionalProperties должен быть false");
        Map<?, ?> properties = (Map<?, ?>) schema.get("properties");
        require(properties != null && properties.size() == 3,
                "ожидалось 3 параметра: " + properties);
        Map<?, ?> city = (Map<?, ?>) properties.get("city");
        Map<?, ?> days = (Map<?, ?>) properties.get("days");
        Map<?, ?> units = (Map<?, ?>) properties.get("units");
        require("string".equals(city.get("type")) && Integer.valueOf(1).equals(city.get("minLength")),
                "city: " + city);
        require(city.get("description") != null, "у city нет описания");
        require("integer".equals(days.get("type"))
                        && Integer.valueOf(1).equals(days.get("minimum"))
                        && Integer.valueOf(7).equals(days.get("maximum"))
                        && Integer.valueOf(3).equals(days.get("default")),
                "days: " + days);
        require(days.get("description") != null, "у days нет описания");
        require(List.of("celsius", "fahrenheit").equals(units.get("enum")),
                "units enum: " + units.get("enum"));
        require("celsius".equals(units.get("default")), "units default: " + units.get("default"));
        require(units.get("description") != null, "у units нет описания");
    }

    private static void success() throws Exception {
        WeatherTool tool = new WeatherTool((city, days, unit) ->
                new WeatherForecast(city, "Россия", "Europe/Moscow", unit,
                        List.of(new ForecastDay("2026-11-30", -6, -4, 0))));
        WeatherCallResult result = tool.call(Map.of("city", "  Москва  "));
        require(!result.error(), "успешный вызов помечен ошибкой: " + result.text());
        JsonNode json = JSON.readTree(result.text());
        require("Москва".equals(json.path("city").asText()), "город: " + json);
        require("Россия".equals(json.path("country").asText()), "страна: " + json);
        require("Europe/Moscow".equals(json.path("timezone").asText()), "timezone: " + json);
        require("°C".equals(json.path("unit").asText()), "единицы: " + json);
        require("open-meteo.com".equals(json.path("source").asText()), "источник: " + json);
        require(!json.path("retrieved_at").asText().isBlank(), "нет retrieved_at");
        require(json.path("days").size() == 1, "дней: " + json.path("days").size());
        JsonNode day = json.path("days").get(0);
        require("2026-11-30".equals(day.path("date").asText()), "дата: " + day);
        require(day.path("tmin").asInt() == -6 && day.path("tmax").asInt() == -4,
                "температуры: " + day);
        require(day.path("precipitation_probability").asInt() == 0, "осадки: " + day);
    }

    private static void defaults() throws Exception {
        int[] seen = new int[1];
        TemperatureUnit[] unit = new TemperatureUnit[1];
        WeatherTool tool = new WeatherTool((city, days, value) -> {
            seen[0] = days;
            unit[0] = value;
            return new WeatherForecast(city, "", "", value,
                    List.of(new ForecastDay("2026-11-30", 0, 1, null)));
        });
        WeatherCallResult result = tool.call(Map.of("city", "Москва"));
        require(!result.error(), "вызов с умолчаниями: " + result.text());
        require(seen[0] == 3, "days по умолчанию: " + seen[0]);
        require(unit[0] == TemperatureUnit.CELSIUS, "units по умолчанию: " + unit[0]);
        JsonNode json = read(result);
        require(json.path("days").get(0).path("precipitation_probability").isNull(),
                "null осадков не сериализован: " + json);
    }

    private static void parameters() throws Exception {
        int[] seenDays = new int[1];
        WeatherTool tool = new WeatherTool((city, days, unit) -> {
            seenDays[0] = days;
            List<ForecastDay> daysList = new ArrayList<>();
            for (int index = 0; index < days; index++) {
                daysList.add(new ForecastDay("2026-11-30", 0, 1, null));
            }
            return new WeatherForecast(city, "", "", unit, daysList);
        });
        WeatherCallResult fahrenheit = tool.call(
                Map.of("city", "Москва", "days", 7, "units", "fahrenheit"));
        require(!fahrenheit.error(), "fahrenheit: " + fahrenheit.text());
        require(seenDays[0] == 7, "days=7 не передан: " + seenDays[0]);
        JsonNode json = read(fahrenheit);
        require("°F".equals(json.path("unit").asText()), "единицы: " + json.path("unit"));
        require(json.path("days").size() == 7, "дней в результате: "
                + json.path("days").size());
        WeatherCallResult oneDay = tool.call(Map.of("city", "Москва", "days", 1));
        require(!oneDay.error() && seenDays[0] == 1, "days=1: " + oneDay.text());
        WeatherCallResult stringDays = tool.call(Map.of("city", "Москва", "days", "2"));
        require(!stringDays.error(), "days строкой: " + stringDays.text());
        WeatherCallResult upper = tool.call(Map.of("city", "Москва", "units", "CELSIUS"));
        require(!upper.error(), "units в верхнем регистре: " + upper.text());
        WeatherCallResult extra = tool.call(Map.of("city", "Москва", "extra", 1));
        require(!extra.error(), "лишний аргумент не должен ломать вызов: " + extra.text());
    }

    private static JsonNode read(WeatherCallResult result) throws Exception {
        return JSON.readTree(result.text());
    }

    private static void errors() {
        WeatherTool unreachable = new WeatherTool((city, days, unit) -> {
            throw new WeatherException("Ошибка: город не найден: Замбезийск");
        });
        WeatherCallResult notFound = unreachable.call(Map.of("city", "Замбезийск"));
        require(notFound.error(), "город не найден должен быть ошибкой");
        require(notFound.text().startsWith("Ошибка:"), "текст: " + notFound.text());

        WeatherTool broken = new WeatherTool((city, days, unit) -> {
            throw new IllegalStateException("boom");
        });
        WeatherCallResult crash = broken.call(Map.of("city", "Москва"));
        require(crash.error() && crash.text().startsWith("Ошибка: boom"),
                "внутренняя ошибка: " + crash.text());

        WeatherTool empty = new WeatherTool((city, days, unit) ->
                new WeatherForecast(city, "", "", unit, List.of()));
        WeatherCallResult noDays = empty.call(Map.of("city", "Москва"));
        require(noDays.error(), "пустой прогноз должен быть ошибкой");

        WeatherTool tool = new WeatherTool((city, days, unit) ->
                new WeatherForecast(city, "", "", unit,
                        List.of(new ForecastDay("2026-11-30", 0, 1, null))));
        require(tool.call(Map.of()).error(), "без city должно быть ошибкой");
        require(tool.call(Map.of("city", "  ")).error(), "пустой city должен быть ошибкой");
        require(tool.call(Map.of("city", 42)).error(), "city не строкой должен быть ошибкой");
        require(tool.call(Map.of("city", "Москва", "days", 0)).error(), "days=0 должен быть ошибкой");
        require(tool.call(Map.of("city", "Москва", "days", 8)).error(), "days=8 должен быть ошибкой");
        require(tool.call(Map.of("city", "Москва", "days", 2.5)).error(),
                "days=2.5 должен быть ошибкой");
        require(tool.call(Map.of("city", "Москва", "units", "kelvin")).error(),
                "неизвестные units должны быть ошибкой");
        require(tool.call(Map.of("city", "Москва", "days", 0)).text().contains("от 1 до 7"),
                "в тексте ошибки нет диапазона");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
