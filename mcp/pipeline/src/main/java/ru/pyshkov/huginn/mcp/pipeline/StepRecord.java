package ru.pyshkov.huginn.mcp.pipeline;

/** Запись шага: вход, выход, флаг перехода и комментарий. */
public record StepRecord(
        String stepId,
        String process,
        String parentStepId,
        String tool,
        String idemKey,
        String inputJson,
        String outputJson,
        String status,
        boolean canProceed,
        String comment,
        String createdAt,
        long durationMs
) {
}
