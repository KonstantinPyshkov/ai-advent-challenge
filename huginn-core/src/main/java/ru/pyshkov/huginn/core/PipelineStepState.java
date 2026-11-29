package ru.pyshkov.huginn.core;

/** Состояние одного шага цепочки для UI и событий. */
public record PipelineStepState(
        int index,
        String tool,
        String status,
        boolean canProceed,
        String comment,
        long durationMs
) {
}
