package ru.pyshkov.huginn.agent.rag;

/**
 * Результат векторного поиска.
 *
 * @param chunkId  идентификатор чанка
 * @param strategy стратегия нарезки
 * @param source   исходный документ
 * @param title    заголовок документа
 * @param section  секция документа
 * @param text     текст чанка
 * @param score    близость по косинусной метрике
 */
public record ScoredChunk(String chunkId,
                          String strategy,
                          String source,
                          String title,
                          String section,
                          String text,
                          double score) {
}
