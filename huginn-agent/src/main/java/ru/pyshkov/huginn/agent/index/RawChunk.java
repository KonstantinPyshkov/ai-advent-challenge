package ru.pyshkov.huginn.agent.index;

/**
 * Результат нарезки документа стратегией.
 *
 * @param text    текст чанка, включая вставленный заголовок секции
 * @param section секция документа, к которой относится чанк
 * @param ordinal порядковый номер чанка внутри документа, начиная с нуля
 */
public record RawChunk(String text, String section, int ordinal) {

    public RawChunk {
        if (text == null || section == null) {
            throw new IllegalArgumentException("Текст и секция чанка обязательны");
        }
    }
}
