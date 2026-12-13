package ru.pyshkov.huginn.core;

/**
 * Статус сохранённого сообщения, если ход не завершился обычным ответом.
 * {@code null} у сообщения означает обычный ход.
 */
public enum MessageStatus {
    /** Остановлено пользователем кнопкой «Стоп». */
    CANCELLED_USER("остановлено · пользователь"),
    /** Остановлено из-за закрытия вкладки или обрыва потока событий. */
    CANCELLED_CLIENT("остановлено · вкладка закрыта"),
    /** Прервано ошибкой модели или генерации. */
    INTERRUPTED("прервано · ошибка");

    private final String label;

    MessageStatus(String label) {
        this.label = label;
    }

    /** Человеческий текст для бейджа статуса в истории. */
    public String label() {
        return label;
    }
}
