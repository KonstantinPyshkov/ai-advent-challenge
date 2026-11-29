package ru.pyshkov.huginn.agent.jobs;

/** Результат сводки: типизированные числа и JSON для журнала. */
public record SummaryOutcome(ScheduleSummary summary, String detailJson) {
}
