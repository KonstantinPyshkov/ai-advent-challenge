package ru.pyshkov.huginn.agent.rag.control;

/**
 * Найденный чанк в результате контрольного запроса.
 *
 * @param chunkId идентификатор
 * @param source  источник
 * @param section раздел
 * @param score   близость
 * @param chars   длина текста
 */
public record RagControlChunk(String chunkId, String source, String section,
                              double score, int chars) {

    public RagControlChunk {
        chunkId = chunkId == null ? "" : chunkId;
        source = source == null ? "" : source;
        section = section == null ? "" : section;
        chars = Math.max(0, chars);
    }
}
