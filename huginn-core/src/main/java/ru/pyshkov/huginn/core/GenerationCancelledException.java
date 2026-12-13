package ru.pyshkov.huginn.core;

/**
 * Кооперативная отмена хода: потребитель событий увидел флаг отмены и
 * прерывает поток к модели. Это не ошибка модели, поэтому в
 * {@code agent_error} она не превращается.
 */
public final class GenerationCancelledException extends RuntimeException {

    private final String reason;

    public GenerationCancelledException(String reason) {
        this(reason, null);
    }

    public GenerationCancelledException(String reason, Throwable cause) {
        super("Генерация остановлена: " + (reason == null ? "client" : reason), cause);
        this.reason = reason == null || reason.isBlank() ? "client" : reason;
    }

    /** Причина отмены: {@code user} или {@code client}. */
    public String reason() {
        return reason;
    }
}
