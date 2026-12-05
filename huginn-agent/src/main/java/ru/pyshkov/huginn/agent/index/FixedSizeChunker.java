package ru.pyshkov.huginn.agent.index;

import java.util.ArrayList;
import java.util.List;

/**
 * Нарезка строго фиксированными окнами без перекрытия.
 *
 * <p>Текст режется подряд по {@code size} знаков ({@link String#substring}),
 * структура документа не учитывается. Секция чанка — ближайший предшествующий
 * заголовок Markdown (для {@code .md}) или объявление класса/метода (для {@code .java}).
 * Пустой документ даёт пустой список чанков.</p>
 */
public final class FixedSizeChunker implements ChunkingStrategy {

    private final int size;

    /** Создаёт чанкер со стандартным окном 1000 знаков. */
    public FixedSizeChunker() {
        this(1000);
    }

    /**
     * Создаёт чанкер с заданным окном.
     *
     * @param size положительный размер окна в знаках
     */
    public FixedSizeChunker(int size) {
        if (size <= 0) {
            throw new IllegalArgumentException("Размер окна должен быть положительным: " + size);
        }
        this.size = size;
    }

    @Override
    public String name() {
        return "fixed";
    }

    @Override
    public List<RawChunk> chunk(CorpusDocument doc) {
        String text = doc.text();
        if (text.isEmpty()) {
            return List.of();
        }
        DocumentStructure.SectionResolver resolver = DocumentStructure.resolver(doc);
        List<RawChunk> chunks = new ArrayList<>();
        int ordinal = 0;
        for (int start = 0; start < text.length(); start += size) {
            int end = Math.min(text.length(), start + size);
            chunks.add(new RawChunk(text.substring(start, end), resolver.sectionAt(start), ordinal));
            ordinal++;
        }
        return chunks;
    }
}
