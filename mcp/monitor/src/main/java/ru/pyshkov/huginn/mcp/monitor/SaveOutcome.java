package ru.pyshkov.huginn.mcp.monitor;

/** Результат сохранения замера. */
public record SaveOutcome(boolean saved, long id, int total, String scheduleId) {
}
