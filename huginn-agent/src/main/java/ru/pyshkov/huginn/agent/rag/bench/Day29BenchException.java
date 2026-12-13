package ru.pyshkov.huginn.agent.rag.bench;

/** Понятная ошибка загрузки данных прогона Дня 29. */
public final class Day29BenchException extends RuntimeException {

    public Day29BenchException(String message) {
        super(message);
    }

    public Day29BenchException(String message, Throwable cause) {
        super(message, cause);
    }
}
