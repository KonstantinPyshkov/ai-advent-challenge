package ru.pyshkov.huginn.agent.jobs;

/** Результат одного сбора: детали для журнала и общее число замеров. */
public record CollectOutcome(String detailJson, int total) {
}
