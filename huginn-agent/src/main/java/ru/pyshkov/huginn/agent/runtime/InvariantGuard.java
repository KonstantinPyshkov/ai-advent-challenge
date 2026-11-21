package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.core.Invariant;
import ru.pyshkov.huginn.core.InvariantCheck;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Проверка готового ответа кодом. Любое упоминание запрещённого термина
 * считается нарушением; для бюджета ищется сумма в окне после слова
 * «бюджет»/«budget».
 */
public final class InvariantGuard {

    private static final int BUDGET_WINDOW = 120;
    private static final int EXCERPT_LENGTH = 400;

    private static final Pattern WHOLE_WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern AMOUNT = Pattern.compile(
            "(\\d{1,3}(?:[ \\u00a0\\u202f]\\d{3})+|\\d+(?:[.,]\\d+)?)"
                    + "\\s*(тыс[а-яё]*\\.?|млн[а-яё]*\\.?|миллион[а-яё]*)?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final InvariantService invariants;
    private final Clock clock;

    public InvariantGuard(InvariantService invariants, Clock clock) {
        this.invariants = invariants;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public GuardResult check(String sessionId, String answer) {
        String text = answer == null ? "" : answer;
        String lower = text.toLowerCase(Locale.ROOT);
        Instant now = Instant.now(clock);
        List<Violation> violations = new ArrayList<>();
        for (InvariantService.ActiveInvariant item : invariants.activeInvariants(sessionId)) {
            Invariant invariant = item.invariant();
            String forbidden = null;
            if (Invariant.FORBIDDEN_TERMS.equals(invariant.enforcement())) {
                List<String> found = new ArrayList<>();
                for (String term : invariant.terms()) {
                    if (containsTerm(lower, term)) {
                        found.add(term.strip());
                    }
                }
                if (!found.isEmpty()) {
                    forbidden = String.join(", ", found);
                }
            } else if (Invariant.MAX_AMOUNT.equals(invariant.enforcement())) {
                Double amount = exceedingAmount(lower, invariant);
                if (amount != null) {
                    forbidden = "сумма " + formatAmount(amount) + " больше лимита "
                            + formatAmount(invariant.maxAmount());
                }
            }
            if (forbidden == null) {
                continue;
            }
            String reason = "Нарушен инвариант «" + invariant.title() + "»: " + forbidden;
            violations.add(new Violation(invariant, item.scope(), forbidden));
            invariants.recordCheck(InvariantCheck.of(sessionId, invariant.id(),
                    item.scope(), now, reason, excerpt(text)));
        }
        if (violations.isEmpty()) {
            return new GuardResult(false, text, List.of(), 0);
        }
        Set<String> titles = new LinkedHashSet<>();
        for (Violation violation : violations) {
            titles.add(violation.invariant().title());
        }
        return new GuardResult(true, refusal(violations),
                List.copyOf(titles), violations.size());
    }

    /**
     * Термин из букв/цифр ищется как целое слово, термин с символами
     * ({@code sk-}, {@code password=}, {@code rm -rf}) — как подстрока.
     */
    static boolean containsTerm(String lowerAnswer, String term) {
        if (term == null || term.isBlank()) {
            return false;
        }
        String needle = term.toLowerCase(Locale.ROOT).strip();
        if (WHOLE_WORD.matcher(needle).matches()) {
            return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(needle)
                            + "(?![\\p{L}\\p{N}])", Pattern.UNICODE_CASE)
                    .matcher(lowerAnswer).find();
        }
        // Префиксы вида sk- и ghp_ ищем только с начала токена и с продолжением:
        // иначе «risk-based» и «task-based» дают ложные блокировки.
        if (needle.endsWith("-") || needle.endsWith("_")) {
            return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(needle)
                            + "(?=[\\p{L}\\p{N}])", Pattern.UNICODE_CASE)
                    .matcher(lowerAnswer).find();
        }
        return lowerAnswer.contains(needle);
    }

    private static Double exceedingAmount(String lowerAnswer, Invariant invariant) {
        Double max = invariant.maxAmount();
        if (max == null) {
            return null;
        }
        for (String context : invariant.contextTerms()) {
            if (context == null || context.isBlank()) {
                continue;
            }
            String needle = context.toLowerCase(Locale.ROOT).strip();
            int from = 0;
            while (true) {
                int index = lowerAnswer.indexOf(needle, from);
                if (index < 0) {
                    break;
                }
                int start = index + needle.length();
                int end = Math.min(lowerAnswer.length(), start + BUDGET_WINDOW);
                Matcher matcher = AMOUNT.matcher(lowerAnswer.substring(start, end));
                while (matcher.find()) {
                    Double value = parseAmount(matcher.group(1), matcher.group(2));
                    if (value != null && value > max) {
                        return value;
                    }
                }
                from = index + needle.length();
            }
        }
        return null;
    }

    private static Double parseAmount(String number, String unit) {
        if (number == null || number.isBlank()) {
            return null;
        }
        String digits = number.replaceAll("[\\s\\u00a0\\u202f]", "").replace(',', '.');
        double value;
        try {
            value = Double.parseDouble(digits);
        } catch (NumberFormatException e) {
            return null;
        }
        if (unit != null) {
            String normalized = unit.toLowerCase(Locale.ROOT);
            if (normalized.startsWith("тыс")) {
                value *= 1_000;
            } else if (normalized.startsWith("млн") || normalized.startsWith("миллион")) {
                value *= 1_000_000;
            }
        }
        return value;
    }

    private static String formatAmount(Double value) {
        if (value == null) {
            return "—";
        }
        return String.format(Locale.ROOT, "%,d", Math.round(value)).replace(',', ' ');
    }

    private static String excerpt(String answer) {
        String text = answer.replaceAll("\\s+", " ").strip();
        return text.length() <= EXCERPT_LENGTH
                ? text : text.substring(0, EXCERPT_LENGTH) + "…";
    }

    private static String refusal(List<Violation> violations) {
        Set<String> titles = new LinkedHashSet<>();
        List<String> forbidden = new ArrayList<>();
        for (Violation violation : violations) {
            titles.add(violation.invariant().title());
            forbidden.add(violation.forbidden());
        }
        StringBuilder text = new StringBuilder("Не могу предложить это решение: оно нарушает ");
        if (titles.size() == 1) {
            text.append("инвариант «").append(titles.iterator().next()).append("».");
        } else {
            text.append("инварианты ");
            int index = 0;
            for (String title : titles) {
                if (index++ > 0) {
                    text.append(", ");
                }
                text.append('«').append(title).append('»');
            }
            text.append('.');
        }
        text.append("\nЗапрещено: ").append(String.join("; ", forbidden)).append(". ");
        text.append("Предлагаю допустимую альтернативу или измените инвариант явной "
                + "командой в config/invariants.json.");
        return text.toString();
    }

    private record Violation(Invariant invariant, String scope, String forbidden) {
    }
}
