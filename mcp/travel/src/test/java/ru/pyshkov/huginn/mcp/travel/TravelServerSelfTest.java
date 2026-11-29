package ru.pyshkov.huginn.mcp.travel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Проверка инструментов поездок: маршруты, прошлые поездки, ошибки. */
public final class TravelServerSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("travel-tools-test");
        String db = dir.resolve("travel.db").toString();
        TravelTools main = new TravelTools(new RouteCatalog(RouteCatalog.MAIN), new TripStore(db));
        TravelTools alt = new TravelTools(new RouteCatalog(RouteCatalog.ALT), new TripStore(db));

        JsonNode route = JSON.readTree(main.routeDistance(
                Map.of("from", "Саранск", "to", "Сочи")).text());
        require(route.path("distanceKm").asInt() == 1_540, "main distance: " + route);
        require(route.path("durationHours").asInt() == 21, "main duration: " + route);
        require("main".equals(route.path("variant").asText()), "main variant: " + route);
        require(route.path("road").asText().contains("М4"), "road: " + route);

        JsonNode altRoute = JSON.readTree(alt.routeDistance(
                Map.of("from", "саранск", "to", "сочи")).text());
        require(altRoute.path("distanceKm").asInt() == 1_560, "alt distance: " + altRoute);
        require(altRoute.path("durationHours").asInt() == 22, "alt duration: " + altRoute);
        require("alt".equals(altRoute.path("variant").asText()), "alt variant: " + altRoute);

        require(main.routeDistance(Map.of("from", "Казань", "to", "Сочи")).error(),
                "неизвестный маршрут должен быть ошибкой");
        require(main.routeDistance(Map.of("from", "Саранск")).error(),
                "без to должна быть ошибка");
        require(main.routeDistance(Map.of("from", "", "to", "Сочи")).error(),
                "пустой from должен быть ошибкой");

        JsonNode past = JSON.readTree(main.pastTrips(Map.of()).text());
        require(past.path("count").asInt() == 3, "count: " + past);
        require(past.path("averageTotal").asInt() == 44_333, "average: " + past);
        require(past.path("destination").asText().equals("Сочи"), "destination: " + past);
        require(past.path("trips").get(0).path("year").asInt() == 2023,
                "первый год: " + past);
        require(past.path("trips").get(0).path("totalRub").asInt() == 38_000,
                "итог 2023: " + past);
        require(past.path("trips").get(1).path("totalRub").asInt() == 44_000,
                "итог 2024: " + past);
        require(past.path("trips").get(2).path("totalRub").asInt() == 51_000,
                "последний итог: " + past);

        JsonNode empty = JSON.readTree(main.pastTrips(Map.of("destination", "Адлер")).text());
        require(empty.path("count").asInt() == 0, "пустая история: " + empty);
        require(empty.path("averageTotal").isNull(), "пустое среднее: " + empty);

        TravelTools reopened = new TravelTools(new RouteCatalog(RouteCatalog.MAIN),
                new TripStore(db));
        require(JSON.readTree(reopened.pastTrips(Map.of()).text())
                .path("count").asInt() == 3, "история не пережила переоткрытие");
        System.out.println("TravelServerSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
