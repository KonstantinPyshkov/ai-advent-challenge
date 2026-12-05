package ru.pyshkov.huginn.agent.index;

/**
 * Ошибка получения эмбеддингов.
 *
 * <p>{@link #statusCode()} содержит HTTP-код ответа, если ошибка пришла от сервера;
 * для таймаутов, сетевых ошибок и некорректного ответа код равен 0.</p>
 */
public final class EmbeddingException extends RuntimeException {

    private final int statusCode;

    public EmbeddingException(String message) {
        this(0, message, null);
    }

    public EmbeddingException(String message, Throwable cause) {
        this(0, message, cause);
    }

    public EmbeddingException(int statusCode, String message) {
        this(statusCode, message, null);
    }

    public EmbeddingException(int statusCode, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    /** HTTP-код ответа или 0, если ответа не было. */
    public int statusCode() {
        return statusCode;
    }
}
