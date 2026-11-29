package ru.pyshkov.huginn.agent.jobs;

/** Запрос на создание задачи из UI. */
public record ScheduleRequest(
        String title,
        String pair,
        int collectIntervalSeconds,
        int summaryIntervalSeconds
) {
}
