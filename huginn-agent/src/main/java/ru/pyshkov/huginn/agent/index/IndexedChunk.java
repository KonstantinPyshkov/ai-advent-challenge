package ru.pyshkov.huginn.agent.index;

/**
 * Чанк, подготовленный к сохранению в индексе.
 *
 * @param strategy имя стратегии нарезки
 * @param source   путь к исходному документу
 * @param title    имя файла, используется как заголовок чанка
 * @param section  секция документа
 * @param chunkId  уникальный идентификатор в рамках стратегии
 * @param ordinal  порядковый номер внутри документа
 * @param text     сохраняемый текст чанка
 * @param chars    число знаков сохраняемого текста
 */
public record IndexedChunk(String strategy,
                           String source,
                           String title,
                           String section,
                           String chunkId,
                           int ordinal,
                           String text,
                           int chars) {

    public IndexedChunk {
        if (strategy == null || source == null || title == null || section == null
                || chunkId == null || text == null) {
            throw new IllegalArgumentException("Поля индексируемого чанка обязательны");
        }
        if (chars < 0 || ordinal < 0) {
            throw new IllegalArgumentException("Размер и порядковый номер чанка не могут быть отрицательными");
        }
    }
}
