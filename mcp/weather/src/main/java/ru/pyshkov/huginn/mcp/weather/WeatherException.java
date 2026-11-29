package ru.pyshkov.huginn.mcp.weather;

/** Ошибка параметров или внешнего API; текст уходит модели как результат. */
public final class WeatherException extends RuntimeException {

    public WeatherException(String message) {
        super(message);
    }
}
