package ru.pyshkov.huginn.mcp.weather;

import java.io.IOException;

/** Получение JSON по URL: отдельный шов, чтобы тесты не ходили в сеть. */
public interface JsonFetcher {

    String get(String url) throws IOException, InterruptedException;
}
