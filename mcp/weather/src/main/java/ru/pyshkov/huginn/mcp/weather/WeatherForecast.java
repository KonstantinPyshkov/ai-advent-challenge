package ru.pyshkov.huginn.mcp.weather;

import java.util.List;

/** Прогноз по городу: место, единицы и дни. */
public record WeatherForecast(
        String city,
        String country,
        String timezone,
        TemperatureUnit unit,
        List<ForecastDay> days
) {

    public WeatherForecast {
        days = days == null ? List.of() : List.copyOf(days);
    }
}
