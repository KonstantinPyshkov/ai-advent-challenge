package ru.pyshkov.huginn.mcp.travel;

import java.util.List;

/** Сводка прошлых поездок: число, средний итог и сами поездки. */
public record TripSummary(String destination, int count, Integer averageTotal, List<Trip> trips) {

    public TripSummary {
        trips = trips == null ? List.of() : List.copyOf(trips);
    }
}
