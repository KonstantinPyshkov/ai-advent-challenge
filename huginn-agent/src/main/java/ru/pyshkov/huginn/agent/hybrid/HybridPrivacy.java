package ru.pyshkov.huginn.agent.hybrid;

import ru.pyshkov.huginn.agent.rag.RagText;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Приватность запроса: решается только кодом, без конфига и промпта.
 *
 * <p>Правило консервативное: сомнение трактуется как приватность, поэтому
 * ложное срабатывание допустимо, а пропуск — нет. Текст нормализуется через
 * {@link RagText#normalize(String)}: регистр, {@code ё}/{@code е}, пробелы.
 * Приватный запрос никогда не уходит в облако.</p>
 */
public final class HybridPrivacy {

    /** Личные данные и документы. */
    private static final List<String> PERSONAL = List.of(
            "паспорт", "инн", "снилс", "лицевой счет", "расчетный счет", "адрес",
            "телефон", "оклад", "зарплат", "резюме", "прописк", "днк", "карта",
            "выписк");

    /** Коммерческая тайна. */
    private static final List<String> COMMERCIAL = List.of(
            "выручк", "маржа", "маржинальн", "фот", "фонд оплаты труда",
            "себестоимост", "коммерческая тайна", "конфиденциально");

    /** Явный запрет отправлять в облако. */
    private static final List<String> EXPLICIT = List.of(
            "не отправляй в облако", "не отправлять в облако", "без облака",
            "только локально");

    /**
     * Короткие маркеры-слова и аббревиатуры: ищутся по границе слова, иначе
     * «инн» ловит «инновация», «фот» — «фото», «карта» — «картина».
     *
     * <p>Основы словоформ ({@code выручк}, {@code выписк}, {@code зарплат},
     * {@code прописк}, {@code себестоимост}) остаются подстрокой: они и
     * предназначены для падежных форм вроде «выручка», «выписки».</p>
     */
    private static final List<String> WHOLE_WORD = List.of("инн", "фот", "карта", "днк");

    /** Готовые шаблоны границы слова для {@link #WHOLE_WORD}. */
    private static final Map<String, Pattern> WHOLE_WORD_PATTERNS = wholeWordPatterns();

    private static Map<String, Pattern> wholeWordPatterns() {
        Map<String, Pattern> patterns = new LinkedHashMap<>();
        for (String marker : WHOLE_WORD) {
            patterns.put(marker, Pattern.compile("(?<![\\p{L}\\p{N}])"
                    + Pattern.quote(marker) + "(?![\\p{L}\\p{N}])"));
        }
        return Map.copyOf(patterns);
    }

    /** Телефон в российском формате. */
    private static final Pattern PHONE = Pattern.compile(
            "\\+?7[\\s\\-()]*\\d{3}[\\s\\-()]*\\d{3}[\\s\\-]*\\d{2}[\\s\\-]*\\d{2}");
    /** Номер банковской карты: четыре группы по четыре цифры. */
    private static final Pattern CARD = Pattern.compile(
            "\\d{4}[ ]?\\d{4}[ ]?\\d{4}[ ]?\\d{4}");
    /** ИНН: ровно 12 цифр. */
    private static final Pattern INN = Pattern.compile("(?<!\\d)\\d{12}(?!\\d)");
    /** СНИЛС: 123-456-789 01. */
    private static final Pattern SNILS = Pattern.compile("\\d{3}-\\d{3}-\\d{3} \\d{2}");
    /** Паспорт: 12 34 567890. */
    private static final Pattern PASSPORT = Pattern.compile("\\d{2} \\d{2} \\d{6}");

    private static final List<Pattern> REGEXES = List.of(PHONE, CARD, INN, SNILS,
            PASSPORT);

    private HybridPrivacy() {
    }

    /**
     * Приватный ли запрос. {@code null} и пустой текст приватными не считаются:
     * маршрутизировать нечего.
     *
     * @param text текст запроса
     * @return {@code true}, если облако запрещено
     */
    public static boolean isPrivate(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String normalized = RagText.normalize(text);
        for (String marker : PERSONAL) {
            if (matches(normalized, marker)) {
                return true;
            }
        }
        for (String marker : COMMERCIAL) {
            if (matches(normalized, marker)) {
                return true;
            }
        }
        for (String marker : EXPLICIT) {
            if (matches(normalized, marker)) {
                return true;
            }
        }
        for (Pattern pattern : REGEXES) {
            if (pattern.matcher(normalized).find()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Маркер {@link #WHOLE_WORD} ищется по границе слова, остальные — как
     * раньше, подстрокой.
     */
    private static boolean matches(String normalized, String marker) {
        Pattern wholeWord = WHOLE_WORD_PATTERNS.get(marker);
        if (wholeWord != null) {
            return wholeWord.matcher(normalized).find();
        }
        return normalized.contains(marker);
    }
}
