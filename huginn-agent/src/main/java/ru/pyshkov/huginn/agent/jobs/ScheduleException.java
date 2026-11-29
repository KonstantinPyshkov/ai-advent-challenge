package ru.pyshkov.huginn.agent.jobs;

/** Ошибка шага планировщика: попадает в журнал как ERROR с текстом. */
public class ScheduleException extends RuntimeException {

    public ScheduleException(String message) {
        super(message);
    }
}
