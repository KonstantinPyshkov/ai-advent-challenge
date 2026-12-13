package ru.pyshkov.huginn.web;

import java.io.IOException;

/**
 * Приёмник SSE-событий хода. В приложении пишет в {@code SseEmitter}, в
 * самотестах — в записывающую заглушку.
 */
@FunctionalInterface
public interface EventSink {

    void send(String name, Object payload) throws IOException;
}
