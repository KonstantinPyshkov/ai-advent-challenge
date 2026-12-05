package ru.pyshkov.huginn.agent.index;

/**
 * Документ локального корпуса.
 *
 * @param source   путь к файлу относительно каталога запуска, например {@code data/documents/x.md}
 * @param fileName имя файла без каталога
 * @param text     полный текст документа
 * @param type     тип разметки
 */
public record CorpusDocument(String source, String fileName, String text, DocumentType type) {

    public CorpusDocument {
        if (source == null || fileName == null || text == null || type == null) {
            throw new IllegalArgumentException("Поля документа корпуса обязательны");
        }
    }
}
