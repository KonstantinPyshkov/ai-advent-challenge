package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.core.ProfileStore;
import ru.pyshkov.huginn.core.UserProfile;

import java.util.Optional;
import java.util.regex.Pattern;

public final class ProfileService {

    private final ProfileStore store;

    public ProfileService(ProfileStore store) {
        this.store = store;
        if (store.active().isEmpty()) {
            store.save(new UserProfile(null, "Профиль 1", "detailed", "code",
                    "formal", "", "", true, true, null, null));
        }
    }

    public UserProfile active() {
        return store.active().orElseGet(() -> store.save(new UserProfile(
                null, "Профиль 1", "detailed", "code", "formal", "", "",
                true, true, null, null)));
    }

    public Optional<UserProfile> observe(String text) {
        String value = text == null ? "" : text.toLowerCase();
        UserProfile current = active();
        if (!current.autoUpdate()) {
            return Optional.empty();
        }
        UserProfile updated = apply(current, value);
        if (updated.equals(current)) {
            return Optional.empty();
        }
        return Optional.of(store.save(updated));
    }

    public String block() {
        UserProfile p = active();
        StringBuilder text = new StringBuilder(
                "Профиль пользователя. Эти требования обязательны и имеют приоритет "
                        + "над общими предпочтениями стиля:\n");
        append(text, "Стиль", style(p.style()));
        append(text, "Формат", format(p.format()));
        append(text, "Тон", tone(p.tone()));
        append(text, "Ограничения", p.constraints());
        append(text, "Предпочтения", p.preferences());
        return text.toString();
    }

    private static String style(String value) {
        return "concise".equals(value) ? "кратко, не более 3–5 предложений"
                : "detailed".equals(value) ? "подробно" : value;
    }

    private static String format(String value) {
        return "no_code".equals(value) ? "без кода"
                : "code".equals(value) ? "с кодом" : value;
    }

    private static String tone(String value) {
        if ("formal".equals(value)) {
            return "формально; обращайся к пользователю на «вы», не используй «ты/тебя/твой»";
        }
        if ("informal".equals(value)) {
            return "неформально; обращайся к пользователю на «ты», не используй «вы/вас/ваш»";
        }
        return value;
    }

    private static void append(StringBuilder text, String label, String value) {
        if (value != null && !value.isBlank()) {
            text.append("- ").append(label).append(": ").append(value).append('\n');
        }
    }

    private UserProfile apply(UserProfile current, String text) {
        String style = current.style();
        String format = current.format();
        String tone = current.tone();
        if (Pattern.compile("(?iu)(^|[^а-яa-z])кратко([^а-яa-z]|$)").matcher(text).find()) {
            style = "concise";
        } else if (Pattern.compile("(?iu)(^|[^а-яa-z])подробно([^а-яa-z]|$)").matcher(text).find()) {
            style = "detailed";
        }
        if (text.contains("без кода")) {
            format = "no_code";
        } else if (text.contains("с кодом") || text.contains("покажи код")) {
            format = "code";
        }
        if (text.contains("неформально") || Pattern.compile("(?iu)(^|[^а-яa-z])на\\s+ты([^а-яa-z]|$)").matcher(text).find()) {
            tone = "informal";
        } else if (Pattern.compile("(?iu)(^|[^а-яa-z])(?<!не\\s)формально([^а-яa-z]|$)").matcher(text).find()
                || Pattern.compile("(?iu)(^|[^а-яa-z])на\\s+вы([^а-яa-z]|$)").matcher(text).find()) {
            tone = "formal";
        }
        String name = current.name();
        var nameMatcher = Pattern.compile("(?iu)(?:меня зовут|зови меня)\\s+([\\p{L}\\-]{2,40})").matcher(text);
        if (nameMatcher.find()) {
            name = nameMatcher.group(1);
        }
        String constraints = current.constraints();
        String preferences = current.preferences();
        if (text.contains("без эмодзи") && !constraints.contains("без эмодзи")) {
            constraints = appendPart(constraints, "без эмодзи");
        }
        var lengthMatcher = Pattern.compile("(?iu)не\\s+длиннее\\s+(\\d+)\\s+(слов|предложений)").matcher(text);
        if (lengthMatcher.find()) {
            constraints = appendPart(constraints,
                    "не длиннее " + lengthMatcher.group(1) + " " + lengthMatcher.group(2));
        }
        var prefMatcher = Pattern.compile("(?iu)(?:предпочитаю|мне нравится|люблю)\\s+([^.!?]{3,120})").matcher(text);
        if (prefMatcher.find()) {
            preferences = appendPart(preferences, prefMatcher.group(1).strip());
        }
        return new UserProfile(current.id(), name, style, format, tone,
                constraints, preferences, current.autoUpdate(),
                true, current.createdAt(), current.updatedAt());
    }

    private static String appendPart(String current, String value) {
        if (current == null || current.isBlank()) {
            return value;
        }
        if (current.contains(value)) {
            return current;
        }
        return current + ", " + value;
    }
}
