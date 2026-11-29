package ru.pyshkov.huginn.core;

import java.util.List;

/** Состояние цепочки в текущем ходе: шаги, статус и строка итога. */
public record PipelineState(
        String processId,
        String title,
        String state,
        List<PipelineStepState> steps,
        String line
) {

    public PipelineState {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }
}
