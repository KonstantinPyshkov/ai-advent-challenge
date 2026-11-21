package ru.pyshkov.huginn.agent.runtime;

/**
 * Нарушение правил конечного автомата задачи. Наследуется от
 * {@link IllegalArgumentException}, чтобы существующие вызовы могли
 * обрабатывать отказ как ошибку аргумента.
 */
public final class TaskRejectedException extends IllegalArgumentException {

    public TaskRejectedException(String message) {
        super(message);
    }
}
