package ru.pyshkov.huginn.agent.rag.bench;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Конфигурация прогона оптимизации локальной LLM (День 29).
 *
 * <p>{@code problem} заполняется загрузчиком, если файл отсутствует, не читается
 * или не проходит валидацию. Такой конфиг не роняет приложение: режим просто
 * выключен, а причина видна в статусе. Поле не является частью JSON-файла.</p>
 *
 * @param enabled          включён ли режим
 * @param questionsPath    путь к контрольным вопросам
 * @param defaultScenario  сценарий по умолчанию: {@code full} или {@code demo}
 * @param topK             число фрагментов RAG
 * @param maxOutputTokens  лимит ответа модели
 * @param keepAlive        время удержания модели в памяти
 * @param memoryBudgetBytes бюджет памяти для выбора конфигурации
 * @param questionCount    число вопросов в файле
 * @param scenarios        сценарии по id
 * @param templates        шаблоны промптов по id
 * @param variants         матрица вариантов в порядке прогона
 * @param problem          причина недоступности конфига или {@code null}
 */
public record Day29Config(
        boolean enabled,
        String questionsPath,
        String defaultScenario,
        int topK,
        int maxOutputTokens,
        String keepAlive,
        long memoryBudgetBytes,
        int questionCount,
        Map<String, Scenario> scenarios,
        Map<String, Day29Template> templates,
        List<Day29Variant> variants,
        String problem
) {

    public static final int VERSION = 1;
    public static final int REQUIRED_VARIANTS = 7;
    public static final int DEFAULT_TOP_K = 5;
    public static final int DEFAULT_MAX_OUTPUT_TOKENS = 400;
    public static final String DEFAULT_KEEP_ALIVE = "10m";
    public static final long DEFAULT_MEMORY_BUDGET_BYTES = 12L * 1024 * 1024 * 1024;
    public static final String DEFAULT_QUESTIONS = "config/day29/rag-eval.json";
    public static final String SCENARIO_FULL = "full";
    public static final String SCENARIO_DEMO = "demo";

    public Day29Config {
        questionsPath = textOr(questionsPath, DEFAULT_QUESTIONS);
        defaultScenario = textOr(defaultScenario, SCENARIO_FULL);
        keepAlive = textOr(keepAlive, DEFAULT_KEEP_ALIVE);
        scenarios = immutableMap(scenarios);
        templates = immutableMap(templates);
        variants = variants == null ? List.of() : List.copyOf(variants);
        questionCount = Math.max(0, questionCount);
    }

    /** Конфиг прочитан и проверен без ошибок. */
    public boolean configured() {
        return problem == null;
    }

    /** Режим можно запускать: конфиг корректен и включён. */
    public boolean usable() {
        return problem == null && enabled;
    }

    /** Сценарий по id или {@code null}. */
    public Scenario scenario(String id) {
        return id == null ? null : scenarios.get(id.strip());
    }

    /** Шаблон по id или {@code null}. */
    public Day29Template template(String id) {
        return id == null ? null : templates.get(id.strip());
    }

    /** Вариант по id или {@code null}. */
    public Day29Variant variant(String id) {
        if (id == null) {
            return null;
        }
        for (Day29Variant variant : variants) {
            if (variant.id().equals(id.strip())) {
                return variant;
            }
        }
        return null;
    }

    /** Безопасный конфиг-заглушка: режим выключен. */
    public static Day29Config disabled(String reason) {
        return new Day29Config(false, DEFAULT_QUESTIONS, SCENARIO_FULL, DEFAULT_TOP_K,
                DEFAULT_MAX_OUTPUT_TOKENS, DEFAULT_KEEP_ALIVE, DEFAULT_MEMORY_BUDGET_BYTES,
                0, Map.of(), Map.of(), List.of(),
                reason == null || reason.isBlank()
                        ? "Режим оптимизации локальной LLM выключен" : reason);
    }

    private static String textOr(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }

    private static <T> Map<String, T> immutableMap(Map<String, T> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    /**
     * Сценарий прогона.
     *
     * @param id           {@code full} или {@code demo}
     * @param questionIds  подмножество вопросов в порядке прогона;
     *                     {@code null} — все вопросы файла
     * @param resultsPath  путь к JSON-отчёту сценария
     * @param selectedPath путь к {@code selected.json} только для full;
     *                     для demo {@code null}
     */
    public record Scenario(String id, List<String> questionIds, String resultsPath,
                           String selectedPath) {
        public Scenario {
            id = id == null ? "" : id.strip();
            questionIds = questionIds == null ? null : List.copyOf(questionIds);
            resultsPath = resultsPath == null ? "" : resultsPath.strip();
            selectedPath = selectedPath == null || selectedPath.isBlank()
                    ? null : selectedPath.strip();
        }

        /** Все вопросы файла, а не подмножество. */
        public boolean allQuestions() {
            return questionIds == null;
        }
    }
}
