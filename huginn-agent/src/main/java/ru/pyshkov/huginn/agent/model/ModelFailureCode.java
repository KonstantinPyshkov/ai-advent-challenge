package ru.pyshkov.huginn.agent.model;

/**
 * Код отказа модели: по нему UI и логи понимают, что именно случилось.
 * Тексты для пользователя строит {@link ModelException#userMessage}.
 */
public enum ModelFailureCode {
    /** Модели нет в Ollama (HTTP 404 или «not found» в теле). */
    MODEL_NOT_FOUND(false),
    /** Модель не поместилась в память. */
    OUT_OF_MEMORY(false),
    /** Ollama недоступна по адресу. */
    UNREACHABLE(true),
    /** Модель не ответила за отведённое время. */
    TIMEOUT(true),
    /** Поток NDJSON оборвался после части ответа. */
    STREAM_BROKEN(true),
    /** Прочий отказ модели. */
    MODEL_ERROR(false);

    private final boolean retryable;

    ModelFailureCode(boolean retryable) {
        this.retryable = retryable;
    }

    /** Есть ли смысл повторить запрос без действий пользователя. */
    public boolean retryable() {
        return retryable;
    }
}
