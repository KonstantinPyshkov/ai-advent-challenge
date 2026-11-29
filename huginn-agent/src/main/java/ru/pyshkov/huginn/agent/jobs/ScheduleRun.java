package ru.pyshkov.huginn.agent.jobs;

import java.time.Instant;

/** Запись журнала: один сбор или одна сводка. */
public record ScheduleRun(
        long id,
        String scheduleId,
        RunKind kind,
        Instant startedAt,
        Instant finishedAt,
        RunStatus status,
        String toolName,
        String detailJson
) {
}
