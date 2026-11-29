package ru.pyshkov.huginn.mcp.travel;

/** Прошлая поездка: год, расстояние и разложенный бюджет. */
public record Trip(
        int year,
        int distanceKm,
        int fuelRub,
        int lodgingRub,
        int foodRub,
        int totalRub,
        String note
) {
}
