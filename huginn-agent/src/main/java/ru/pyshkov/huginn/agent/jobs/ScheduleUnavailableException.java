package ru.pyshkov.huginn.agent.jobs;

/** MCP-сервер планировщика недоступен: ответ 409, задача не создаётся. */
public final class ScheduleUnavailableException extends ScheduleException {

    public ScheduleUnavailableException(String message) {
        super(message);
    }
}
