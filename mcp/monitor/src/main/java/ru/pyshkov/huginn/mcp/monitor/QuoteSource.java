package ru.pyshkov.huginn.mcp.monitor;

/** Порт источника котировок. */
public interface QuoteSource {

    Quote fetch(String pair);
}
