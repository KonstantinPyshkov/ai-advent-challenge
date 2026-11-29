package ru.pyshkov.huginn.agent.jobs;

import java.time.Instant;

/** Задача планировщика; счётчики накопительные и переживают обрезку журнала. */
public record ScheduleTask(
        String id,
        String title,
        String kind,
        String pair,
        int collectIntervalSeconds,
        int summaryIntervalSeconds,
        boolean enabled,
        int collectCount,
        int errorCount,
        int summaryCount,
        Instant createdAt
) {
}
