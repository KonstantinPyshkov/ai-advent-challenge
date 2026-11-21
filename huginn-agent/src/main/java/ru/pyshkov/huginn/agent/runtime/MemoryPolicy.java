package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.core.MemoryKind;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Политика памяти: какие ключи перезаписываются, какие копятся списком,
 * какие удаляются после задачи. Источник — файл или встроенный набор.
 */
public final class MemoryPolicy {

    public static final String SOURCE_FILE = "file";
    public static final String SOURCE_DEFAULT = "default";

    private final int version;
    private final String source;
    private final MemoryKind defaultKind;
    private final List<MemoryRule> rules;
    private final Map<String, MemoryRule> byAlias;

    public MemoryPolicy(int version, String source, MemoryKind defaultKind,
                        List<MemoryRule> rules) {
        this.version = version;
        this.source = source;
        this.defaultKind = defaultKind == null ? MemoryKind.SINGLE : defaultKind;
        this.rules = List.copyOf(rules);
        Map<String, MemoryRule> index = new LinkedHashMap<>();
        for (MemoryRule rule : this.rules) {
            index.put(normalize(rule.key()), rule);
            for (String alias : rule.aliases()) {
                index.put(normalize(alias), rule);
            }
        }
        this.byAlias = Map.copyOf(index);
    }

    public static MemoryPolicy defaults() {
        List<MemoryRule> rules = List.of(
                new MemoryRule("срок", "Срок", MemoryKind.SINGLE,
                        List.of("дедлайн", "срок сдачи", "дата сдачи", "deadline")),
                new MemoryRule("статус", "Статус", MemoryKind.SINGLE,
                        List.of("состояние", "status")),
                new MemoryRule("версия", "Версия", MemoryKind.SINGLE,
                        List.of("version")),
                new MemoryRule("бюджет", "Бюджет", MemoryKind.SINGLE,
                        List.of("budget", "бюджет проекта")),
                new MemoryRule("подход", "Подход", MemoryKind.SINGLE,
                        List.of("выбранный подход", "approach")),
                new MemoryRule("требование", "Требование", MemoryKind.SINGLE,
                        List.of("требования", "requirement")),
                new MemoryRule("проект", "Проект", MemoryKind.SINGLE,
                        List.of("project", "название проекта")),
                new MemoryRule("цель", "Цель", MemoryKind.SINGLE,
                        List.of("задача", "goal", "цель проекта")),
                new MemoryRule("принятые решения", "Принятые решения", MemoryKind.LIST,
                        List.of("решения", "решение", "принятое решение", "решили")),
                new MemoryRule("рабочая заметка", "Рабочая заметка", MemoryKind.EPHEMERAL,
                        List.of("заметка", "черновик", "todo", "рабочая память"))
        );
        return new MemoryPolicy(1, SOURCE_DEFAULT, MemoryKind.SINGLE, rules);
    }

    public int version() {
        return version;
    }

    public String source() {
        return source;
    }

    public MemoryKind defaultKind() {
        return defaultKind;
    }

    public List<MemoryRule> rules() {
        return rules;
    }

    public Resolved resolve(String rawKey) {
        String normalized = normalize(rawKey);
        if (normalized.isEmpty()) {
            normalized = "факт";
        }
        MemoryRule rule = byAlias.get(normalized);
        if (rule != null) {
            return new Resolved(rule.key(), rule.title(), rule.kind());
        }
        String title = rawKey == null || rawKey.isBlank() ? normalized : rawKey.strip();
        return new Resolved(normalized, title, defaultKind);
    }

    public Map<String, Integer> kindCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (MemoryKind kind : MemoryKind.values()) {
            counts.put(kind.name(), 0);
        }
        for (MemoryRule rule : rules) {
            counts.merge(rule.kind().name(), 1, Integer::sum);
        }
        return counts;
    }

    /** Описание ключей для промпта извлечения фактов. */
    public String promptBlock() {
        StringBuilder text = new StringBuilder("Известные ключи памяти:\n");
        for (MemoryRule rule : rules) {
            text.append("- ").append(rule.key()).append(" — ")
                    .append(label(rule.kind()));
            if (!rule.aliases().isEmpty()) {
                text.append("; алиасы: ").append(String.join(", ", rule.aliases()));
            }
            text.append('\n');
        }
        text.append("Если факт не подходит ни под один ключ, придумай короткий новый ключ.\n");
        return text.toString();
    }

    public List<Map<String, Object>> view() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (MemoryRule rule : rules) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", rule.key());
            item.put("title", rule.title());
            item.put("kind", rule.kind().name());
            item.put("aliases", rule.aliases());
            result.add(item);
        }
        return result;
    }

    public static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().toLowerCase(Locale.ROOT)
                .replace('ё', 'е')
                .replaceAll("\\s+", " ");
    }

    private static String label(MemoryKind kind) {
        return switch (kind) {
            case SINGLE -> "перезапись";
            case LIST -> "список";
            case EPHEMERAL -> "до завершения задачи";
        };
    }

    public record Resolved(String key, String title, MemoryKind kind) {
    }
}
