package ru.pyshkov.huginn.agent.jobs;

import java.time.Instant;

/** Тип задачи планировщика: реестр, а не хардкод в раннере. */
public interface ScheduledJob {

    String kind();

    CollectOutcome collect(ScheduleTask task, ToolCaller tools, ScheduleConfig config);

    SummaryOutcome summary(ScheduleTask task, ToolCaller tools, ScheduleConfig config,
                           int collects, int errors, Instant periodTo);
}
