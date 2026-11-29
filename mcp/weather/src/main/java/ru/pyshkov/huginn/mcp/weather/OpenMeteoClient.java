package ru.pyshkov.huginn.mcp.weather;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Open-Meteo: геокодинг города и прогноз на 1–7 дней.
 *
 * <p>Два последовательных запроса укладываются в общий бюджет 7 с: клиент
 * проверяет остаток перед каждым запросом, а {@link HttpJsonFetcher} ограничивает
 * подключение 2 с и запрос 3 с. Ошибки возвращаются доменным исключением,
 * которое инструмент превращает в результат с {@code isError}.</p>
 */
public final class OpenMeteoClient implements WeatherSource {

    static final Duration TOTAL_BUDGET = Duration.ofSeconds(7);

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GEOCODE_URL =
            "https://geocoding-api.open-meteo.com/v1/search?name=%s&count=1&language=ru&format=json";
    private static final String FORECAST_URL =
            "https://api.open-meteo.com/v1/forecast?latitude=%s&longitude=%s"
                    + "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                    + "&timezone=auto&forecast_days=%d&temperature_unit=%s";

    private final JsonFetcher fetcher;
    private final LongSupplier nanoClock;

    public OpenMeteoClient() {
        this(new HttpJsonFetcher());
    }

    public OpenMeteoClient(JsonFetcher fetcher) {
        this(fetcher, System::nanoTime);
    }

    OpenMeteoClient(JsonFetcher fetcher, LongSupplier nanoClock) {
        this.fetcher = fetcher;
        this.nanoClock = nanoClock;
    }

    @Override
    public WeatherForecast forecast(String city, int days, TemperatureUnit unit) {
        if (city == null || city.isBlank()) {
            throw new WeatherException("Ошибка: параметр city не должен быть пустым");
        }
        if (days < 1 || days > 7) {
            throw new WeatherException("Ошибка: параметр days должен быть от 1 до 7");
        }
        String requested = city.strip();
        long started = nanoClock.getAsLong();
        String geocoding = fetch(geocodeUrl(requested), started);
        Place place = parsePlace(geocoding, requested);
        String forecast = fetch(forecastUrl(place, days, unit), started);
        return parseForecast(forecast, place, unit);
    }

    private String fetch(String url, long started) {
        if (elapsedMillis(started) > TOTAL_BUDGET.toMillis()) {
            throw new WeatherException("Ошибка: Open-Meteo не ответил за 7 с");
        }
        try {
            String body = fetcher.get(url);
            if (body == null || body.isBlank()) {
                throw new WeatherException("Ошибка: Open-Meteo вернул пустой ответ");
            }
            if (elapsedMillis(started) > TOTAL_BUDGET.toMillis()) {
                throw new WeatherException("Ошибка: Open-Meteo не ответил за 7 с");
            }
            return body;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WeatherException("Ошибка: запрос к Open-Meteo прерван");
        } catch (IOException e) {
            throw new WeatherException("Ошибка: Open-Meteo недоступен: " + reason(e));
        }
    }

    private Place parsePlace(String body, String requested) {
        try {
            JsonNode results = JSON.readTree(body).path("results");
            if (!results.isArray() || results.isEmpty()) {
                throw new WeatherException("Ошибка: город не найден: " + requested);
            }
            JsonNode first = results.get(0);
            if (!first.hasNonNull("latitude") || !first.hasNonNull("longitude")) {
                throw new WeatherException("Ошибка: Open-Meteo не вернул координаты города");
            }
            return new Place(
                    text(first, "name", requested),
                    text(first, "country", ""),
                    text(first, "timezone", ""),
                    first.path("latitude").asDouble(),
                    first.path("longitude").asDouble());
        } catch (JsonProcessingException e) {
            throw new WeatherException("Ошибка: Open-Meteo вернул некорректный ответ");
        }
    }

    private WeatherForecast parseForecast(String body, Place place, TemperatureUnit unit) {
        try {
            JsonNode daily = JSON.readTree(body).path("daily");
            JsonNode dates = daily.path("time");
            JsonNode maxima = daily.path("temperature_2m_max");
            JsonNode minima = daily.path("temperature_2m_min");
            JsonNode precipitation = daily.path("precipitation_probability_max");
            int count = dates.size();
            if (count == 0 || maxima.size() < count || minima.size() < count) {
                throw new WeatherException("Ошибка: Open-Meteo вернул пустой прогноз");
            }
            List<ForecastDay> days = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                Integer probability = index < precipitation.size() && !precipitation.get(index).isNull()
                        ? precipitation.get(index).asInt()
                        : null;
                days.add(new ForecastDay(
                        dates.get(index).asText(),
                        round(minima.get(index)),
                        round(maxima.get(index)),
                        probability));
            }
            return new WeatherForecast(place.name(), place.country(), place.timezone(), unit, days);
        } catch (JsonProcessingException e) {
            throw new WeatherException("Ошибка: Open-Meteo вернул некорректный ответ");
        }
    }

    private static String geocodeUrl(String city) {
        return GEOCODE_URL.formatted(URLEncoder.encode(city, StandardCharsets.UTF_8));
    }

    private static String forecastUrl(Place place, int days, TemperatureUnit unit) {
        return FORECAST_URL.formatted(
                Double.toString(place.latitude()),
                Double.toString(place.longitude()),
                days,
                unit.id());
    }

    private static int round(JsonNode node) {
        if (node == null || node.isNull()) {
            throw new WeatherException("Ошибка: в прогнозе нет температуры");
        }
        return (int) Math.round(node.asDouble());
    }

    private static String text(JsonNode node, String field, String fallback) {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : fallback;
    }

    private long elapsedMillis(long started) {
        return (nanoClock.getAsLong() - started) / 1_000_000L;
    }

    private static String reason(IOException error) {
        if (error instanceof HttpTimeoutException) {
            return "таймаут";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private record Place(String name, String country, String timezone,
                         double latitude, double longitude) {
    }
}
