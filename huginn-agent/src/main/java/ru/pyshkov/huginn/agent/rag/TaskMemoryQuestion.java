package ru.pyshkov.huginn.agent.rag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Шаблоны вопроса о памяти задачи.
 *
 * <p>Два разных набора фраз: явный вопрос о памяти, на который отвечает модель
 * по блоку «Память задачи», и расширенный набор «не извлекать факты» для
 * {@code FactsService}. Широкие фразы вроде «какова цель» не являются явным
 * вопросом о памяти, иначе обычный вопрос ушёл бы из RAG в память без
 * источников корпуса.</p>
 */
public final class TaskMemoryQuestion {

    private static final String[] ANSWER_MARKERS = {
            "память\\s+задачи",
            "(?<![\\p{L}])напомни(?![\\p{L}])",
            "что\\s+уже\\s+уточнено",
            "покажи\\s+память"
    };

    /**
     * Прежние фразы памяти Недели 3 сохраняются, чтобы поведение
     * {@code FactsService} для них не изменилось.
     */
    private static final String[] SKIP_MARKERS = {
            "память\\s+задачи",
            "(?<![\\p{L}])напомни(?![\\p{L}])",
            "что\\s+уже\\s+уточнено",
            "покажи\\s+память",
            "что\\s+(сейчас\\s+)?записано",
            "назови\\s+(текущее\\s+)?значени",
            "скопируй",
            "текущее\\s+значение\\s+факта",
            "проверь\\s+память",
            "какова\\s+цель",
            "какие\\s+ограничения",
            "что\\s+уточнили"
    };

    private static final List<Pattern> ANSWER = patterns(ANSWER_MARKERS);
    private static final List<Pattern> SKIP = patterns(SKIP_MARKERS);

    private TaskMemoryQuestion() {
    }

    /**
     * Явный вопрос о памяти задачи: «память задачи», «напомни»,
     * «что уже уточнено», «покажи память».
     *
     * @param message сообщение пользователя
     * @return {@code true}, если это явный вопрос о памяти
     */
    public static boolean triggersAnswer(String message) {
        return matches(ANSWER, message);
    }

    /**
     * Расширенный набор фраз, на которых {@code FactsService} не извлекает
     * факты: явный вопрос о памяти плюс прежние фразы и «какова цель»,
     * «какие ограничения», «что уточнили».
     *
     * @param message сообщение пользователя
     * @return {@code true}, если факты извлекать не нужно
     */
    public static boolean skipsFacts(String message) {
        return matches(SKIP, message);
    }

    private static boolean matches(List<Pattern> patterns, String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String normalized = message.trim().toLowerCase(Locale.ROOT)
                .replace('ё', 'е').replaceAll("\\s+", " ");
        for (Pattern pattern : patterns) {
            if (pattern.matcher(normalized).find()) {
                return true;
            }
        }
        return false;
    }

    private static List<Pattern> patterns(String[] markers) {
        List<Pattern> result = new ArrayList<>();
        for (String marker : markers) {
            result.add(Pattern.compile(marker));
        }
        return List.copyOf(result);
    }
}
