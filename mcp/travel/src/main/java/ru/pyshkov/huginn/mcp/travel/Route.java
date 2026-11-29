package ru.pyshkov.huginn.mcp.travel;

/** Маршрут из каталога: расстояние, время и дорога. */
public record Route(
        String from,
        String to,
        int distanceKm,
        int durationHours,
        String road,
        String variant
) {
}
