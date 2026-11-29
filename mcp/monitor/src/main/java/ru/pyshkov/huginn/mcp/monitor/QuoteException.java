package ru.pyshkov.huginn.mcp.monitor;

/** Доменная ошибка мониторинга: инструмент превращает её в результат isError. */
public final class QuoteException extends RuntimeException {

    public QuoteException(String message) {
        super(message);
    }
}
