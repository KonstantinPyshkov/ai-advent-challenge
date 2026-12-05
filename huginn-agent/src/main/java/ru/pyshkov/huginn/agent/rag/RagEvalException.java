package ru.pyshkov.huginn.agent.rag;

/** Ошибка конфигурации, валидации или прогона RAG-проверки. */
public final class RagEvalException extends RuntimeException {

    public RagEvalException(String message) {
        super(message);
    }

    public RagEvalException(String message, Throwable cause) {
        super(message, cause);
    }
}
