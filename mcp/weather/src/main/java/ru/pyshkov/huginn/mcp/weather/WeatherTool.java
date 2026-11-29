package ru.pyshkov.huginn.mcp.weather;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Инструмент {@code weather_forecast}: проверяет аргументы, вызывает источник
 * и отдаёт компактный JSON. Любая проблема становится результатом с ошибкой.
 */
public final class WeatherTool {

    public static final String NAME = "weather_forecast";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int DEFAULT_DAYS = 3;

    private final WeatherSource source;

    public WeatherTool(WeatherSource source) {
        this.source = source;
    }

    public WeatherCallResult call(Map<String, Object> arguments) {
        try {
            String city = city(arguments);
            int days = days(arguments);
            TemperatureUnit unit = unit(arguments);
            WeatherForecast forecast = source.forecast(city, days, unit);
            return new WeatherCallResult(toJson(forecast), false);
        } catch (WeatherException e) {
            return new WeatherCallResult(e.getMessage(), true);
        } catch (RuntimeException e) {
            return new WeatherCallResult("Ошибка: " + message(e), true);
        }
    }

    private static String city(Map<String, Object> arguments) {
        Object value = arguments == null ? null : arguments.get("city");
        if (value == null) {
            throw new WeatherException("Ошибка: параметр city обязателен");
        }
        if (!(value instanceof String text)) {
            throw new WeatherException("Ошибка: параметр city должен быть строкой");
        }
        if (text.isBlank()) {
            throw new WeatherException("Ошибка: параметр city не должен быть пустым");
        }
        return text.strip();
    }

    private static int days(Map<String, Object> arguments) {
        Object value = arguments == null ? null : arguments.get("days");
        if (value == null) {
            return DEFAULT_DAYS;
        }
        int result;
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (raw != Math.rint(raw)) {
                throw new WeatherException("Ошибка: параметр days должен быть целым числом");
            }
            result = number.intValue();
        } else if (value instanceof String text) {
            try {
                result = Integer.parseInt(text.strip());
            } catch (NumberFormatException e) {
                throw new WeatherException("Ошибка: параметр days должен быть целым числом");
            }
        } else {
            throw new WeatherException("Ошибка: параметр days должен быть целым числом");
        }
        if (result < 1 || result > 7) {
            throw new WeatherException("Ошибка: параметр days должен быть от 1 до 7");
        }
        return result;
    }

    private static TemperatureUnit unit(Map<String, Object> arguments) {
        Object value = arguments == null ? null : arguments.get("units");
        if (value == null) {
            return TemperatureUnit.CELSIUS;
        }
        if (!(value instanceof String text)) {
            throw new WeatherException("Ошибка: параметр units должен быть celsius или fahrenheit");
        }
        return TemperatureUnit.parse(text);
    }

    private static String toJson(WeatherForecast forecast) {
        if (forecast.days().isEmpty()) {
            throw new WeatherException("Ошибка: Open-Meteo вернул пустой прогноз");
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("city", forecast.city());
        root.put("country", forecast.country());
        root.put("timezone", forecast.timezone());
        root.put("unit", forecast.unit().label());
        root.put("source", "open-meteo.com");
        root.put("retrieved_at", Instant.now().toString());
        List<Map<String, Object>> days = new ArrayList<>();
        for (ForecastDay day : forecast.days()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("date", day.date());
            item.put("tmin", day.tmin());
            item.put("tmax", day.tmax());
            item.put("precipitation_probability", day.precipitationProbability());
            days.add(item);
        }
        root.put("days", days);
        try {
            return JSON.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new WeatherException("Ошибка: не удалось сформировать результат");
        }
    }

    private static String message(RuntimeException error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
