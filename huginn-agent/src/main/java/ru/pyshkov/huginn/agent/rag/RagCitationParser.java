package ru.pyshkov.huginn.agent.rag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Разбирает сырой ответ модели на текст, источники и цитаты.
 *
 * <p>Парсер терпим к регистру маркеров, пустым строкам и маркерам списка
 * {@code -}/{@code *}. Битые строки пропускаются, а причина попадает в
 * {@link Parsed#error()}; исключения наружу не выбрасываются.</p>
 */
public final class RagCitationParser {

    private static final String SOURCES = "источники:";
    private static final String QUOTES = "цитаты:";

    private static final Pattern MARKER = Pattern.compile("^\\s*([-*])?\\s*(.+?)\\s*$");
    private static final Pattern ITEM = Pattern.compile("^\\s*[-*]?\\s*\\[(\\d+)]\\s*(.*)$");
    /** Строка источника/цитаты памяти задачи: {@code [M] ...}. */
    private static final Pattern MEMORY_ITEM = Pattern.compile(
            "^\\s*[-*]?\\s*\\[M]\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final String MEMORY_SOURCE = "память задачи";
    private static final Pattern ANSWER_PREFIX = Pattern.compile("(?iu)^\\s*ответ\\s*:\\s*");
    private static final Pattern REFUSAL = Pattern.compile("(?isu)^\\s*не\\s+знаю.*");
    private static final Pattern SEPARATOR = Pattern.compile("\\s*[·|—]\\s*");

    private RagCitationParser() {
    }

    /**
     * Разбирает сырой ответ модели.
     *
     * @param raw сырой текст; {@code null} считается пустым ответом
     * @return разобранные части без исключений
     */
    public static Parsed parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new Parsed("", List.of(), List.of(), false, "");
        }
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<String> answerLines = new ArrayList<>();
        List<String> sourceLines = new ArrayList<>();
        List<String> quoteLines = new ArrayList<>();
        Section section = Section.ANSWER;
        for (String line : lines) {
            Section marker = marker(line);
            if (marker != null) {
                section = marker;
                continue;
            }
            switch (section) {
                case ANSWER -> answerLines.add(line);
                case SOURCES -> sourceLines.add(line);
                case QUOTES -> quoteLines.add(line);
            }
        }

        StringBuilder errors = new StringBuilder();
        List<ParsedSource> sources = parseSources(sourceLines, errors);
        List<ParsedQuote> quotes = parseQuotes(quoteLines, errors);
        String answer = cleanAnswer(String.join("\n", answerLines));
        return new Parsed(answer, sources, quotes, isRefusal(answer), errors.toString());
    }

    private static Section marker(String line) {
        if (line == null) {
            return null;
        }
        Matcher matcher = MARKER.matcher(line);
        if (!matcher.matches()) {
            return null;
        }
        String value = matcher.group(2).strip().toLowerCase(Locale.ROOT);
        if (SOURCES.equals(value)) {
            return Section.SOURCES;
        }
        if (QUOTES.equals(value)) {
            return Section.QUOTES;
        }
        return null;
    }

    private static List<ParsedSource> parseSources(List<String> lines, StringBuilder errors) {
        List<ParsedSource> parsed = new ArrayList<>();
        int memoryIndex = 0;
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            Matcher memory = MEMORY_ITEM.matcher(line);
            if (memory.matches()) {
                ParsedSource source = memorySource(memory.group(1).strip(), line, errors,
                        -1 - memoryIndex);
                if (source != null) {
                    memoryIndex++;
                    parsed.add(source);
                }
                continue;
            }
            Matcher matcher = ITEM.matcher(line);
            if (!matcher.matches()) {
                appendError(errors, "не разобран источник: " + line.strip());
                continue;
            }
            int index = number(matcher.group(1), line, errors);
            if (index < 0) {
                continue;
            }
            String rest = matcher.group(2).strip();
            String[] fields = rest.isEmpty() ? new String[0] : SEPARATOR.split(rest, -1);
            String source = field(fields, 0);
            String section = field(fields, 1);
            String chunkId = field(fields, 2);
            parsed.add(new ParsedSource(index, source, section, chunkId, line.strip(), false));
        }
        return parsed;
    }

    /**
     * Источник памяти задачи: {@code [M] память задачи · <ключ>}. В разобранном
     * источнике синтетический отрицательный индекс уникален и не пересекается с
     * номерами фрагментов {@code [N]}.
     */
    private static ParsedSource memorySource(String rest, String line, StringBuilder errors,
                                             int index) {
        String[] fields = rest.isEmpty() ? new String[0] : SEPARATOR.split(rest, -1);
        String key = field(fields, 1);
        if (key.isEmpty()) {
            appendError(errors, "не разобран источник памяти: " + line.strip());
            return null;
        }
        String source = firstNonBlank(field(fields, 0), MEMORY_SOURCE);
        return new ParsedSource(index, source, key, "", line.strip(), true);
    }

    private static List<ParsedQuote> parseQuotes(List<String> lines, StringBuilder errors) {
        List<ParsedQuote> parsed = new ArrayList<>();
        int number = 0;
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            Matcher memory = MEMORY_ITEM.matcher(line);
            if (memory.matches()) {
                // Цитата со ссылкой на [M] не подтверждает утверждение из
                // фрагментов: пропускаем её и фиксируем причину.
                appendError(errors, "цитата на память задачи пропущена: " + line.strip());
                continue;
            }
            Matcher matcher = ITEM.matcher(line);
            if (!matcher.matches()) {
                appendError(errors, "не разобрана цитата: " + line.strip());
                continue;
            }
            String rest = matcher.group(2);
            Quoted quoted = quoted(rest);
            if (quoted == null) {
                appendError(errors, "не разобрана цитата: " + line.strip());
                continue;
            }
            int sourceIndex = number(matcher.group(1), line, errors);
            if (sourceIndex < 0) {
                continue;
            }
            number++;
            parsed.add(new ParsedQuote(number, sourceIndex, quoted.text(), line.strip()));
        }
        return parsed;
    }

    private static int number(String digits, String line, StringBuilder errors) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            appendError(errors, "не разобран номер в строке: " + line.strip());
            return -1;
        }
    }

    private static Quoted quoted(String rest) {
        Quoted best = null;
        for (Pattern pattern : List.of(
                Pattern.compile("«([^»]*)»"),
                Pattern.compile("“([^”]*)”"),
                Pattern.compile("\"([^\"]*)\""))) {
            Matcher matcher = pattern.matcher(rest);
            if (matcher.find() && (best == null || matcher.start() < best.start())) {
                best = new Quoted(matcher.start(), matcher.group(1));
            }
        }
        return best;
    }

    private static String field(String[] fields, int index) {
        if (index >= fields.length || fields[index] == null) {
            return "";
        }
        return fields[index].strip();
    }

    private static String firstNonBlank(String preferred, String fallback) {
        return preferred == null || preferred.isBlank()
                ? (fallback == null ? "" : fallback) : preferred;
    }

    private static void appendError(StringBuilder errors, String message) {
        if (!errors.isEmpty()) {
            errors.append("; ");
        }
        errors.append(message);
    }

    private static String cleanAnswer(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder cleaned = new StringBuilder();
        String text = value.replace("\r\n", "\n").replace('\r', '\n');
        for (String line : text.split("\n", -1)) {
            // Строки-ограждения Markdown-кода (``` и ```lang) не являются
            // содержимым ответа: убираем их, текст внутри блока сохраняем.
            if (line.strip().startsWith("```")) {
                continue;
            }
            if (!cleaned.isEmpty()) {
                cleaned.append('\n');
            }
            cleaned.append(line);
        }
        return ANSWER_PREFIX.matcher(cleaned.toString()).replaceFirst("").strip();
    }

    private static boolean isRefusal(String answer) {
        return answer != null && REFUSAL.matcher(answer).matches();
    }

    private enum Section {
        ANSWER, SOURCES, QUOTES
    }

    private record Quoted(int start, String text) {
    }

    /**
     * Разобранный ответ модели.
     *
     * @param answer  текст ответа без служебных блоков
     * @param sources источники из блока «Источники:»
     * @param quotes  цитаты из блока «Цитаты:»
     * @param refusal ответ начинается с «не знаю»
     * @param error   понятное описание пропущенных строк или пустая строка
     */
    public record Parsed(String answer, List<ParsedSource> sources,
                         List<ParsedQuote> quotes, boolean refusal, String error) {

        public Parsed {
            answer = answer == null ? "" : answer;
            sources = sources == null ? List.of() : List.copyOf(sources);
            quotes = quotes == null ? List.of() : List.copyOf(quotes);
            error = error == null ? "" : error;
        }
    }

    /**
     * Строка блока источников.
     *
     * @param index    номер {@code [N]}; для памяти задачи — синтетический
     *                 уникальный отрицательный индекс
     * @param source   источник
     * @param section  раздел или ключ памяти задачи
     * @param chunkId  идентификатор чанка
     * @param raw      исходная строка
     * @param memory   источник прочитан из памяти задачи ({@code [M]})
     */
    public record ParsedSource(int index, String source, String section,
                               String chunkId, String raw, boolean memory) {

        public ParsedSource {
            source = source == null ? "" : source;
            section = section == null ? "" : section;
            chunkId = chunkId == null ? "" : chunkId;
            raw = raw == null ? "" : raw;
        }
    }

    /**
     * Строка блока цитат.
     *
     * @param index       порядковый номер цитаты с единицы
     * @param sourceIndex номер фрагмента {@code [N]}
     * @param text        текст внутри кавычек
     * @param raw         исходная строка
     */
    public record ParsedQuote(int index, int sourceIndex, String text, String raw) {

        public ParsedQuote {
            text = text == null ? "" : text;
            raw = raw == null ? "" : raw;
        }
    }
}
