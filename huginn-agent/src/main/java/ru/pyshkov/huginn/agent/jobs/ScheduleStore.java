package ru.pyshkov.huginn.agent.jobs;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Порт хранения задач и журнала планировщика. */
public interface ScheduleStore {

    List<ScheduleTask> list();

    Optional<ScheduleTask> find(String id);

    ScheduleTask create(ScheduleTask task);

    void delete(String id);

    ScheduleRun addRun(String scheduleId, RunKind kind, Instant startedAt, Instant finishedAt,
                       RunStatus status, String toolName, String detailJson);

    List<ScheduleRun> runs(String scheduleId, int limit);

    Optional<ScheduleRun> lastRun(String scheduleId);

    Optional<ScheduleRun> lastSummary(String scheduleId);
}
