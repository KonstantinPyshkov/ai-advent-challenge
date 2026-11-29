package ru.pyshkov.huginn.mcp.weather;

/** Порт источника прогноза: адаптер подстраивается под этот контракт. */
public interface WeatherSource {

    WeatherForecast forecast(String city, int days, TemperatureUnit unit);
}
