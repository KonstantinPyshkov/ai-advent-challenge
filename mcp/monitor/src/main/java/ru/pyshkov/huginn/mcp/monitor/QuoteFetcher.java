package ru.pyshkov.huginn.mcp.monitor;

import java.io.IOException;

/** Порт HTTP-запроса: в тестах подменяется без сети. */
public interface QuoteFetcher {

    String get(String url) throws IOException, InterruptedException;
}
