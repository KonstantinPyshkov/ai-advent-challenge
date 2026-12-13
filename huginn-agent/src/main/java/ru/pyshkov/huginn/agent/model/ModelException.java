package ru.pyshkov.huginn.agent.model;

/**
 * Отказ модели с кодом и человеческим текстом. Сообщение исключения — это
 * готовый текст для пользователя, без stack trace.
 */
public class ModelException extends RuntimeException {

    private final ModelFailureCode code;

    public ModelException(String message) {
        this(message, ModelFailureCode.MODEL_ERROR, null);
    }

    public ModelException(String message, Throwable cause) {
        this(message, ModelFailureCode.MODEL_ERROR, cause);
    }

    public ModelException(String message, ModelFailureCode code) {
        this(message, code, null);
    }

    public ModelException(String message, ModelFailureCode code, Throwable cause) {
        super(message, cause);
        this.code = code == null ? ModelFailureCode.MODEL_ERROR : code;
    }

    /** Код отказа; по умолчанию {@link ModelFailureCode#MODEL_ERROR}. */
    public ModelFailureCode code() {
        return code;
    }

    /** Стоит ли повторять запрос без действий пользователя. */
    public boolean retryable() {
        return code.retryable();
    }
}
