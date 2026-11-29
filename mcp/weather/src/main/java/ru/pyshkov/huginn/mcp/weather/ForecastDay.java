package ru.pyshkov.huginn.mcp.weather;

/** Один день прогноза: дата, минимум, максимум и вероятность осадков. */
public record ForecastDay(
        String date,
        int tmin,
        int tmax,
        Integer precipitationProbability
) {
}
