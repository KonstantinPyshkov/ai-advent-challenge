package ru.pyshkov.huginn.mcp.weather;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public final class OpenMeteoClientSelfTest {

    private static final String GEOCODING = """
            {"results":[{"id":524901,"name":"Москва","latitude":55.75204,
             "longitude":37.61781,"timezone":"Europe/Moscow","country":"Россия"}]}
            """;

    private static final String FORECAST = """
            {"latitude":55.78,"longitude":37.57,"timezone":"Europe/Moscow",
             "daily":{"time":["2026-11-29","2026-11-30","2026-12-01"],
              "temperature_2m_max":[-2.2,-4.4,-3.9],
              "temperature_2m_min":[-4.2,-6.0,-5.9],
              "precipitation_probability_max":[10,null,5]}}
            """;

    public static void main(String[] args) {
        success();
        fahrenheit();
        cityNotFound();
        missingCoordinates();
        brokenResponses();
        apiFailure();
        budget();
        parameters();
        System.out.println("OpenMeteoClientSelfTest OK");
    }

    private static void success() {
        FakeFetcher fetcher = new FakeFetcher(GEOCODING, FORECAST);
        WeatherForecast forecast = new OpenMeteoClient(fetcher)
                .forecast("Москва", 3, TemperatureUnit.CELSIUS);

        require(fetcher.urls.size() == 2, "запросов: " + fetcher.urls.size());
        require(fetcher.urls.get(0).startsWith("https://geocoding-api.open-meteo.com"),
                "первый запрос не геокодинг: " + fetcher.urls.get(0));
        require(fetcher.urls.get(0).contains("name=%D0%9C%D0%BE%D1%81%D0%BA%D0%B2%D0%B0"),
                "город не закодирован: " + fetcher.urls.get(0));
        require(fetcher.urls.get(1).contains("forecast_days=3"), "days не передан");
        require(fetcher.urls.get(1).contains("temperature_unit=celsius"), "единицы не переданы");
        require(fetcher.urls.get(1).contains("latitude=55.75204"), "широта не передана");
        require(fetcher.urls.get(1).contains("longitude=37.61781"), "долгота не передана");
        require(fetcher.urls.get(1).contains(
                        "daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max"),
                "набор daily не тот: " + fetcher.urls.get(1));

        require("Москва".equals(forecast.city()), "город: " + forecast.city());
        require("Россия".equals(forecast.country()), "страна: " + forecast.country());
        require("Europe/Moscow".equals(forecast.timezone()), "timezone: " + forecast.timezone());
        require(forecast.days().size() == 3, "дней: " + forecast.days().size());

        ForecastDay first = forecast.days().get(0);
        require(first.date().equals("2026-11-29"), "дата: " + first.date());
        require(first.tmin() == -4 && first.tmax() == -2,
                "округление: " + first.tmin() + " / " + first.tmax());
        require(first.precipitationProbability() == 10, "осадки: " + first);
        require(forecast.days().get(1).precipitationProbability() == null,
                "null осадков потерян: " + forecast.days().get(1));
        require(forecast.days().get(2).tmin() == -6, "минимум третьего дня: "
                + forecast.days().get(2).tmin());
    }

    private static void fahrenheit() {
        FakeFetcher fetcher = new FakeFetcher(GEOCODING, FORECAST);
        WeatherForecast forecast = new OpenMeteoClient(fetcher)
                .forecast("Москва", 2, TemperatureUnit.FAHRENHEIT);
        require(forecast.unit() == TemperatureUnit.FAHRENHEIT, "единицы: " + forecast.unit());
        require(fetcher.urls.get(1).contains("temperature_unit=fahrenheit"),
                "fahrenheit не передан: " + fetcher.urls.get(1));
        require(fetcher.urls.get(1).contains("forecast_days=2"), "days не передан");
    }

    private static void cityNotFound() {
        RuntimeException error = expect(() -> new OpenMeteoClient(
                new FakeFetcher("{\"generationtime_ms\":0.1}", FORECAST))
                .forecast("Замбезийск", 3, TemperatureUnit.CELSIUS));
        require(error.getMessage().contains("город не найден: Замбезийск"),
                "текст: " + error.getMessage());
    }

    private static void missingCoordinates() {
        RuntimeException error = expect(() -> new OpenMeteoClient(new FakeFetcher(
                "{\"results\":[{\"name\":\"Москва\",\"country\":\"Россия\","
                        + "\"timezone\":\"Europe/Moscow\"}]}", FORECAST))
                .forecast("Москва", 3, TemperatureUnit.CELSIUS));
        require(error.getMessage().contains("координаты"),
                "текст: " + error.getMessage());
    }

    private static void budget() {
        AtomicLong clock = new AtomicLong();
        JsonFetcher slow = url -> {
            clock.addAndGet(8_000_000_000L);
            return url.contains("geocoding-api") ? GEOCODING : FORECAST;
        };
        RuntimeException error = expect(() -> new OpenMeteoClient(slow, clock::get)
                .forecast("Москва", 3, TemperatureUnit.CELSIUS));
        require(error.getMessage().contains("не ответил за 7 с"),
                "текст: " + error.getMessage());
    }

    private static void brokenResponses() {
        RuntimeException geocoding = expect(() -> new OpenMeteoClient(
                new FakeFetcher("{ not json", FORECAST))
                .forecast("Москва", 3, TemperatureUnit.CELSIUS));
        require(geocoding.getMessage().contains("некорректный ответ"),
                "текст: " + geocoding.getMessage());

        RuntimeException forecast = expect(() -> new OpenMeteoClient(
                new FakeFetcher(GEOCODING, "{\"daily\":{}}"))
                .forecast("Москва", 3, TemperatureUnit.CELSIUS));
        require(forecast.getMessage().contains("пустой прогноз"),
                "текст: " + forecast.getMessage());
    }

    private static void apiFailure() {
        RuntimeException error = expect(() -> new OpenMeteoClient(
                new FakeFetcher(new IOException("HTTP 503"), GEOCODING, FORECAST))
                .forecast("Москва", 3, TemperatureUnit.CELSIUS));
        require(error.getMessage().startsWith("Ошибка: Open-Meteo недоступен: HTTP 503"),
                "текст: " + error.getMessage());
    }

    private static void parameters() {
        OpenMeteoClient client = new OpenMeteoClient(new FakeFetcher(GEOCODING, FORECAST));
        require(expect(() -> client.forecast(" ", 3, TemperatureUnit.CELSIUS))
                .getMessage().contains("city"), "пустой city");
        require(expect(() -> client.forecast("Москва", 0, TemperatureUnit.CELSIUS))
                .getMessage().contains("от 1 до 7"), "days=0");
        require(expect(() -> client.forecast("Москва", 8, TemperatureUnit.CELSIUS))
                .getMessage().contains("от 1 до 7"), "days=8");
    }

    private static RuntimeException expect(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException error) {
            return error;
        }
        throw new AssertionError("ожидалась ошибка, но вызов прошёл");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeFetcher implements JsonFetcher {

        private final String geocoding;
        private final String forecast;
        private final IOException failure;
        private final List<String> urls = new ArrayList<>();

        FakeFetcher(String geocoding, String forecast) {
            this(null, geocoding, forecast);
        }

        FakeFetcher(IOException failure, String geocoding, String forecast) {
            this.failure = failure;
            this.geocoding = geocoding;
            this.forecast = forecast;
        }

        @Override
        public String get(String url) throws IOException {
            urls.add(url);
            if (failure != null) {
                throw failure;
            }
            return url.contains("geocoding-api") ? geocoding : forecast;
        }
    }
}
