package ru.pyshkov.huginn.mcp.travel;

/** Доменная ошибка поездок: инструмент превращает её в результат isError. */
public final class TravelException extends RuntimeException {

    public TravelException(String message) {
        super(message);
    }
}
