package ru.pyshkov.huginn.agent.pipeline;

import java.util.List;

/** Процесс: имя, сервер-источник и объявленный порядок шагов. */
public record PipelineDefinition(String id, String title, String server, List<PipelineStep> steps) {

    public static final PipelineDefinition EMPTY =
            new PipelineDefinition("", "", "", List.of());

    public PipelineDefinition {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    public boolean empty() {
        return steps.isEmpty();
    }

    public int size() {
        return steps.size();
    }

    public PipelineStep step(int index) {
        return steps.get(index);
    }

    public String toolAt(int index) {
        return index >= 0 && index < steps.size() ? steps.get(index).tool() : "";
    }

    public int indexOf(String tool) {
        for (PipelineStep step : steps) {
            if (step.tool().equals(tool)) {
                return step.index();
            }
        }
        return -1;
    }
}
