package ru.pyshkov.huginn.mcp.weather;

import java.util.Locale;

/** Единицы температуры: значение из параметра и подпись для результата. */
public enum TemperatureUnit {

    CELSIUS("celsius", "°C"),
    FAHRENHEIT("fahrenheit", "°F");

    private final String id;
    private final String label;

    TemperatureUnit(String id, String label) {
        this.id = id;
        this.label = label;
    }

    public String id() {
        return id;
    }

    public String label() {
        return label;
    }

    public static TemperatureUnit parse(String value) {
        if (value == null || value.isBlank()) {
            return CELSIUS;
        }
        String normalized = value.strip().toLowerCase(Locale.ROOT);
        for (TemperatureUnit unit : values()) {
            if (unit.id.equals(normalized)) {
                return unit;
            }
        }
        throw new WeatherException("Ошибка: параметр units должен быть celsius или fahrenheit");
    }
}
