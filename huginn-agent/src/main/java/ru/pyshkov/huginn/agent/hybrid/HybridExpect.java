package ru.pyshkov.huginn.agent.hybrid;

import java.util.ArrayList;
import java.util.List;

/**
 * Ожидания от ответа на запрос Дня 30.
 *
 * <p>Маршрут задаётся только для отчёта и проверки прогона: само решение
 * принимает {@link HybridRouter} по коду, а не по этому полю. {@code facts} —
 * группы фактов; группа верна, если в ответе есть хотя бы одна альтернатива.
 * Альтернативы внутри строки разделяются символом {@code |}.</p>
 *
 * @param route     ожидаемый маршрут: {@code LOCAL}, {@code LOCAL_ONLY},
 *                  {@code CLOUD} или {@code LOCAL_OR_CLOUD}
 * @param facts     группы фактов
 * @param format    обязательный формат ответа: {@code json}, {@code code},
 *                  {@code steps} или {@code null}
 * @param keys      обязательные ключи JSON-объекта или объектов массива
 * @param arraySize ожидаемый размер JSON-массива или {@code null}
 * @param signature сигнатура функции для кода или {@code null}
 * @param steps     число шагов плана для формата {@code steps} или {@code null}
 * @param minChars  минимальная длина ответа в знаках
 */
public record HybridExpect(
        String route,
        List<List<String>> facts,
        String format,
        List<String> keys,
        Integer arraySize,
        String signature,
        Integer steps,
        int minChars
) {

    public static final String LOCAL = "LOCAL";
    public static final String LOCAL_ONLY = "LOCAL_ONLY";
    public static final String CLOUD = "CLOUD";
    public static final String LOCAL_OR_CLOUD = "LOCAL_OR_CLOUD";

    public static final String FORMAT_JSON = "json";
    public static final String FORMAT_CODE = "code";
    public static final String FORMAT_STEPS = "steps";

    public HybridExpect {
        route = route == null || route.isBlank() ? LOCAL_OR_CLOUD : route.strip();
        if (!LOCAL.equals(route) && !LOCAL_ONLY.equals(route)
                && !CLOUD.equals(route) && !LOCAL_OR_CLOUD.equals(route)) {
            throw new IllegalArgumentException("Неизвестный ожидаемый маршрут: " + route);
        }
        facts = copyFacts(facts);
        format = format == null || format.isBlank() ? null : format.strip();
        if (format != null && !FORMAT_JSON.equals(format) && !FORMAT_CODE.equals(format)
                && !FORMAT_STEPS.equals(format)) {
            throw new IllegalArgumentException("Неизвестный формат ответа: " + format);
        }
        keys = keys == null ? List.of() : List.copyOf(keys);
        signature = signature == null || signature.isBlank() ? null : signature.strip();
        minChars = Math.max(0, minChars);
    }

    /** Ожидания по умолчанию: любой маршрут, без фактов, минимум 1 знак. */
    public static HybridExpect any() {
        return new HybridExpect(LOCAL_OR_CLOUD, List.of(), null, List.of(), null,
                null, null, 1);
    }

    private static List<List<String>> copyFacts(List<List<String>> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        List<List<String>> copy = new ArrayList<>(source.size());
        for (List<String> group : source) {
            if (group == null || group.isEmpty()) {
                throw new IllegalArgumentException("Группа фактов не может быть пустой");
            }
            copy.add(List.copyOf(group));
        }
        return List.copyOf(copy);
    }
}
