package ru.pyshkov.huginn.mcp.weather;

/** Результат вызова инструмента: текст для модели и признак ошибки. */
public record WeatherCallResult(String text, boolean error) {
}
