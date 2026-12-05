package ru.pyshkov.huginn.agent.rag;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Токенизатор лексического поиска.
 *
 * <p>Текст приводится к нижнему регистру с заменой {@code ё} на {@code е}.
 * Токены: версии вида {@code 0.1.11} (целиком), латинские идентификаторы
 * ({@code collectToolCalls} — целиком плюс части camelCase), числа и русские
 * слова. Слова короче двух символов отбрасываются. У русских слов длиной от
 * шести символов срезается одно окончание из списка {@link #ENDINGS}, стем
 * короче четырёх символов не допускается.</p>
 */
final class LexicalTokenizer {

    private static final Pattern TOKEN = Pattern.compile(
            "\\d+(?:\\.\\d+)+|[A-Za-z_][A-Za-z0-9_]*|\\d+|[А-Яа-я]+");

    /** Окончания в порядке применения: первое подходящее срезается (как в задании). */
    private static final List<String> ENDINGS = List.of(
            "ями", "ами", "ого", "ему", "ыми", "ими",
            "ая", "яя", "ое", "ее", "ые", "ие", "ой", "ей", "ых", "их",
            "ом", "ем", "ам", "ям", "ах", "ях", "ую", "юю",
            "а", "я", "о", "е", "ы", "и", "у", "ю", "ь",
            "ть", "ет", "ют", "ит", "ат", "ят", "ся");

    private static final int MIN_TOKEN_LENGTH = 2;
    private static final int STEM_MIN_LENGTH = 4;
    private static final int STEM_MIN_WORD_LENGTH = 6;

    private LexicalTokenizer() {
    }

    /** Разбивает текст на токены; порядок сохраняется, дубликаты не удаляются. */
    static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String prepared = text.replace('ё', 'е').replace('Ё', 'Е');
        Matcher matcher = TOKEN.matcher(prepared);
        List<String> tokens = new ArrayList<>();
        while (matcher.find()) {
            String raw = matcher.group();
            char first = raw.charAt(0);
            if (Character.isDigit(first)) {
                if (raw.length() >= MIN_TOKEN_LENGTH) {
                    tokens.add(raw.toLowerCase(Locale.ROOT));
                }
            } else if (isLatin(first)) {
                addLatin(tokens, raw);
            } else {
                addCyrillic(tokens, raw);
            }
        }
        return List.copyOf(tokens);
    }

    private static boolean isLatin(char symbol) {
        return (symbol >= 'A' && symbol <= 'Z') || (symbol >= 'a' && symbol <= 'z')
                || symbol == '_';
    }

    private static void addLatin(List<String> tokens, String raw) {
        String lowered = raw.toLowerCase(Locale.ROOT);
        if (lowered.length() < MIN_TOKEN_LENGTH) {
            return;
        }
        tokens.add(lowered);
        if (lowered.length() <= 4) {
            return;
        }
        Set<String> parts = new LinkedHashSet<>(splitCamelCase(raw));
        for (String part : parts) {
            String value = part.toLowerCase(Locale.ROOT);
            if (value.length() >= MIN_TOKEN_LENGTH && !value.equals(lowered)) {
                tokens.add(value);
            }
        }
    }

    /** Делит идентификатор по {@code _} и границам camelCase; пустые части отбрасываются. */
    private static List<String> splitCamelCase(String raw) {
        List<String> parts = new ArrayList<>();
        for (String segment : raw.split("_+")) {
            if (segment.isEmpty()) {
                continue;
            }
            int start = 0;
            for (int index = 1; index < segment.length(); index++) {
                char symbol = segment.charAt(index);
                char previous = segment.charAt(index - 1);
                boolean boundary = Character.isUpperCase(symbol)
                        && (Character.isLowerCase(previous) || Character.isDigit(previous));
                if (boundary) {
                    parts.add(segment.substring(start, index));
                    start = index;
                }
            }
            parts.add(segment.substring(start));
        }
        return parts;
    }

    private static void addCyrillic(List<String> tokens, String raw) {
        String lowered = raw.toLowerCase(Locale.ROOT);
        if (lowered.length() < MIN_TOKEN_LENGTH) {
            return;
        }
        tokens.add(stem(lowered));
    }

    /** Срезает одно окончание из {@link #ENDINGS}; стем не короче четырёх символов. */
    private static String stem(String word) {
        if (word.length() < STEM_MIN_WORD_LENGTH) {
            return word;
        }
        for (String ending : ENDINGS) {
            if (word.endsWith(ending)) {
                String stem = word.substring(0, word.length() - ending.length());
                if (stem.length() >= STEM_MIN_LENGTH) {
                    return stem;
                }
            }
        }
        return word;
    }
}
