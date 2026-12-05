package ru.pyshkov.huginn.agent.index;

import java.util.List;

/** Стратегия нарезки документа на чанки. */
public interface ChunkingStrategy {

    /** Имя стратегии, попадающее в идентификаторы чанков и метрики. */
    String name();

    /** Возвращает чанки документа в порядке следования по тексту. */
    List<RawChunk> chunk(CorpusDocument doc);
}
