package ru.pyshkov.huginn.agent.rag;

/**
 * Ошибка RAG-поиска: эмбеддинг вопроса или обращение к векторному индексу.
 *
 * <p>Ошибки не проглатываются и не приводят к тихому откату: вызывающий код
 * должен показать текст ошибки и явно выключить RAG.</p>
 */
public final class RagException extends RuntimeException {

    public RagException(String message) {
        super(message);
    }

    public RagException(String message, Throwable cause) {
        super(message, cause);
    }
}
