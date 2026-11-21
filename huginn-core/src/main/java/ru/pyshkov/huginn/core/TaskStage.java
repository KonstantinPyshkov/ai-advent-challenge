package ru.pyshkov.huginn.core;

public enum TaskStage {
    INTAKE,
    PLANNING,
    EXECUTION,
    VALIDATION,
    DONE;

    public boolean canMoveTo(TaskStage target) {
        return target != null && next() == target;
    }

    public TaskStage next() {
        return switch (this) {
            case INTAKE -> PLANNING;
            case PLANNING -> EXECUTION;
            case EXECUTION -> VALIDATION;
            case VALIDATION -> DONE;
            case DONE -> null;
        };
    }
}
