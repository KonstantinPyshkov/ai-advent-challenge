package ru.pyshkov.huginn.agent.rag;

/**
 * Источник, который модель указала в ответе.
 *
 * @param index    номер {@code [N]} из блока «Источники:»
 * @param source   исходный документ
 * @param section  раздел документа
 * @param chunkId  идентификатор чанка
 * @param score    близость чанка; {@code 0}, если неизвестна
 * @param origin   {@code vector}, {@code lexical}, {@code both} или пустая строка
 */
public record RagSource(int index,
                        String source,
                        String section,
                        String chunkId,
                        double score,
                        String origin) {

    /** Источник прочитан из блока «Память задачи», а не из фрагмента базы. */
    public static final String ORIGIN_MEMORY = "memory";

    public RagSource {
        source = source == null ? "" : source;
        section = section == null ? "" : section;
        chunkId = chunkId == null ? "" : chunkId;
        origin = origin == null ? "" : origin;
    }
}
