package ru.pyshkov.huginn.agent.rag;

/**
 * Цитата из ответа модели и результат её сверки с чанком.
 *
 * @param index       порядковый номер цитаты в блоке «Цитаты:» с единицы
 * @param text        текст цитаты без внешних кавычек
 * @param sourceIndex номер {@code [N]} фрагмента, из которого взята цитата
 * @param source      исходный документ
 * @param section     раздел документа
 * @param chunkId     идентификатор чанка
 * @param verified    найдена ли цитата в тексте чанка дословно
 * @param reason      причина неудачи или пустая строка
 */
public record RagQuote(int index,
                       String text,
                       int sourceIndex,
                       String source,
                       String section,
                       String chunkId,
                       boolean verified,
                       String reason) {

    public RagQuote {
        text = text == null ? "" : text;
        source = source == null ? "" : source;
        section = section == null ? "" : section;
        chunkId = chunkId == null ? "" : chunkId;
        reason = reason == null ? "" : reason;
    }
}
