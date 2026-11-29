package ru.pyshkov.huginn.agent.jobs;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Реестр типов задач планировщика. */
public final class JobRegistry {

    private final Map<String, ScheduledJob> jobs = new LinkedHashMap<>();

    public JobRegistry(List<ScheduledJob> jobs) {
        for (ScheduledJob job : jobs) {
            ScheduledJob previous = this.jobs.put(job.kind(), job);
            if (previous != null) {
                throw new IllegalArgumentException("Дублирующийся тип задачи: " + job.kind());
            }
        }
    }

    public ScheduledJob get(String kind) {
        ScheduledJob job = jobs.get(kind);
        if (job == null) {
            throw new ScheduleException("Неизвестный тип задачи планировщика: " + kind);
        }
        return job;
    }

    public List<String> kinds() {
        return List.copyOf(jobs.keySet());
    }
}
