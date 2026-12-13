package ru.pyshkov.huginn.agent.rag.control;

/** Понятная ошибка контрольного прогона. */
public final class RagControlException extends RuntimeException {

    private final boolean conflict;

    public RagControlException(String message) {
        this(message, false, null);
    }

    public RagControlException(String message, Throwable cause) {
        this(message, false, cause);
    }

    public RagControlException(String message, boolean conflict) {
        this(message, conflict, null);
    }

    public RagControlException(String message, boolean conflict, Throwable cause) {
        super(message, cause);
        this.conflict = conflict;
    }

    /** Ошибка состояния (дубль, неверный порядок, неполный прогон). */
    public boolean conflict() {
        return conflict;
    }
}
