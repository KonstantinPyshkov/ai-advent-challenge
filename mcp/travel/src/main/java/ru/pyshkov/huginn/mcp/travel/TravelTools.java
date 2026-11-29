package ru.pyshkov.huginn.mcp.travel;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Два инструмента поездок: расстояние по маршруту и прошлые поездки.
 * Любая проблема — результат с isError, а не исключение наружу.
 */
public final class TravelTools {

    public static final String ROUTE = "route_distance";
    public static final String PAST = "past_trips";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final RouteCatalog routes;
    private final TripStore trips;

    public TravelTools(RouteCatalog routes, TripStore trips) {
        this.routes = routes;
        this.trips = trips;
    }

    public TravelCallResult routeDistance(Map<String, Object> arguments) {
        try {
            String from = text(arguments, "from");
            String to = text(arguments, "to");
            Route route = routes.find(from, to);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("from", route.from());
            result.put("to", route.to());
            result.put("distanceKm", route.distanceKm());
            result.put("durationHours", route.durationHours());
            result.put("road", route.road());
            result.put("variant", route.variant());
            return ok(json(result));
        } catch (TravelException e) {
            return new TravelCallResult(e.getMessage(), true);
        } catch (RuntimeException e) {
            return new TravelCallResult("Ошибка: " + message(e), true);
        }
    }

    public TravelCallResult pastTrips(Map<String, Object> arguments) {
        try {
            String destination = optionalText(arguments, "destination", "Сочи");
            TripSummary summary = trips.read(destination);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("destination", summary.destination());
            result.put("count", summary.count());
            result.put("averageTotal", summary.averageTotal());
            List<Map<String, Object>> items = new ArrayList<>();
            for (Trip trip : summary.trips()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("year", trip.year());
                item.put("distanceKm", trip.distanceKm());
                item.put("fuelRub", trip.fuelRub());
                item.put("lodgingRub", trip.lodgingRub());
                item.put("foodRub", trip.foodRub());
                item.put("totalRub", trip.totalRub());
                item.put("note", trip.note());
                items.add(item);
            }
            result.put("trips", items);
            return ok(json(result));
        } catch (TravelException e) {
            return new TravelCallResult(e.getMessage(), true);
        } catch (RuntimeException e) {
            return new TravelCallResult("Ошибка: " + message(e), true);
        }
    }

    private static String text(Map<String, Object> arguments, String key) {
        Object value = arguments == null ? null : arguments.get(key);
        if (value == null) {
            throw new TravelException("Ошибка: параметр " + key + " обязателен");
        }
        if (value instanceof String string) {
            if (string.isBlank()) {
                throw new TravelException("Ошибка: параметр " + key
                        + " не должен быть пустым");
            }
            return string.strip();
        }
        if (value instanceof Number number) {
            return number.toString();
        }
        throw new TravelException("Ошибка: параметр " + key + " должен быть строкой");
    }

    private static String optionalText(Map<String, Object> arguments, String key,
                                       String fallback) {
        Object value = arguments == null ? null : arguments.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof String string) {
            return string.isBlank() ? fallback : string.strip();
        }
        return value.toString();
    }

    private static TravelCallResult ok(String text) {
        return new TravelCallResult(text, false);
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new TravelException("Ошибка: не удалось сформировать результат");
        }
    }

    private static String message(RuntimeException error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
