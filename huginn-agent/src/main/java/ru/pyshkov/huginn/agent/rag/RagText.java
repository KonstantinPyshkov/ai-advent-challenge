package ru.pyshkov.huginn.agent.rag;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Детерминированная нормализация текста для проверки якорей и фактов.
 *
 * <p>Приводит регистр, заменяет {@code ё} на {@code е}, удаляет мягкий перенос
 * {@code \u00AD} и Markdown-обратные кавычки, заменяет неразрывные пробелы
 * и схлопывает пробелы. Остальная пунктуация не удаляется и не заменяется.</p>
 */
public final class RagText {

    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}]+");

    private RagText() {
    }

    /** Нормализует текст; {@code null} превращается в пустую строку. */
    public static String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String value = text.replace("\u00AD", "")
                .replace("`", "")
                .replace('\u00A0', ' ')
                .replace('\u202F', ' ')
                .replace('\u2007', ' ')
                .replace('\u2009', ' ')
                .toLowerCase(Locale.ROOT)
                .replace('ё', 'е');
        return WHITESPACE.matcher(value).replaceAll(" ").strip();
    }

    /** Проверяет, что нормализованный {@code needle} входит в нормализованный {@code haystack}. */
    public static boolean contains(String haystack, String needle) {
        String normalizedNeedle = normalize(needle);
        if (normalizedNeedle.isEmpty()) {
            return false;
        }
        return normalize(haystack).contains(normalizedNeedle);
    }
}
