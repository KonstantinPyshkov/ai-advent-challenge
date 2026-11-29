package ru.pyshkov.huginn.mcp.monitor;

/** Результат инструмента: текст и признак ошибки. */
public record MonitorCallResult(String text, boolean error) {
}
