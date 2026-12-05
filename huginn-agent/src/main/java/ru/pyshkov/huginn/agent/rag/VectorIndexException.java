package ru.pyshkov.huginn.agent.rag;

/**
 * Ошибка векторного индекса.
 *
 * <p>{@link #statusCode()} содержит HTTP-код ответа Qdrant, если ошибка пришла
 * от сервера; для таймаутов, сетевых ошибок и некорректного ответа код равен 0.</p>
 */
public final class VectorIndexException extends RuntimeException {

    private final int statusCode;

    public VectorIndexException(String message) {
        this(0, message, null);
    }

    public VectorIndexException(String message, Throwable cause) {
        this(0, message, cause);
    }

    public VectorIndexException(int statusCode, String message) {
        this(statusCode, message, null);
    }

    public VectorIndexException(int statusCode, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    /** HTTP-код ответа Qdrant или 0, если ответа не было. */
    public int statusCode() {
        return statusCode;
    }
}
