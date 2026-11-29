package ru.pyshkov.huginn.mcp.travel;

/** Результат инструмента поездок: текст и признак ошибки. */
public record TravelCallResult(String text, boolean error) {
}
