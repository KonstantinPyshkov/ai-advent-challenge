package ru.pyshkov.huginn.agent.rag;

import java.util.regex.Pattern;

/**
 * Проверяет, что цитата дословно входит в текст чанка.
 *
 * <p>Нормализация отдельная от {@link RagText}: регистр, буквы, пунктуация и
 * обратные кавычки сохраняются, иначе «дословно» перестаёт быть строгим.
 * Меняются только мягкий перенос, неразрывные пробелы, пробельные серии,
 * {@code ё/е} и типографские кавычки.</p>
 */
public final class RagCitationVerifier {

    /** Причина, когда нормализованной цитаты нет в тексте чанка. */
    public static final String NOT_FOUND_REASON = "не найдена в источнике";

    /** Причина, когда цитата пустая. */
    public static final String EMPTY_REASON = "пустая цитата";

    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}]+");

    /** Нормализует текст чанка, сохраняя регистр и пунктуацию. */
    public static String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String value = text.replace("\u00AD", "")
                .replace('\u00A0', ' ')
                .replace('\u202F', ' ')
                .replace('\u2007', ' ')
                .replace('\u2009', ' ')
                .replace('ё', 'е')
                .replace('Ё', 'Е')
                .replace('«', '"')
                .replace('»', '"')
                .replace('„', '"')
                .replace('“', '"')
                .replace('”', '"')
                .replace('‟', '"');
        return WHITESPACE.matcher(value).replaceAll(" ").strip();
    }

    /** Нормализует цитату и срезает внешние кавычки. */
    public static String normalizeQuote(String quote) {
        String value = normalize(quote);
        while (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1).strip();
        }
        return value;
    }

    /**
     * Проверяет цитату по полному тексту чанка.
     *
     * @param quote     цитата из ответа модели
     * @param chunkText полный текст чанка
     * @return результат с причиной неудачи
     */
    public Verification verify(String quote, String chunkText) {
        String needle = normalizeQuote(quote);
        if (needle.isEmpty()) {
            return new Verification(false, EMPTY_REASON);
        }
        String haystack = normalize(chunkText);
        if (haystack.isEmpty() || !haystack.contains(needle)) {
            return new Verification(false, NOT_FOUND_REASON);
        }
        return new Verification(true, "");
    }

    /**
     * Результат сверки цитаты.
     *
     * @param verified цитата найдена дословно
     * @param reason   причина неудачи или пустая строка
     */
    public record Verification(boolean verified, String reason) {

        public Verification {
            reason = reason == null ? "" : reason;
        }
    }
}
