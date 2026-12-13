package ru.pyshkov.huginn.agent.rag.control;

import java.util.List;

/**
 * Одна попытка ответа модели в контрольном прогоне.
 *
 * @param n               номер попытки с единицы
 * @param formatValid     JSON-схема прошла проверку
 * @param errors          короткие причины невалидности
 * @param refused         модель отказалась
 * @param answer          текст ответа
 * @param sources         источники
 * @param citations       цитаты
 * @param latencyMs       длительность попытки
 * @param firstTokenMs    время до первого токена
 * @param tokensPerSecond скорость генерации или {@code null}
 * @param promptTokens    токенов промпта
 * @param completionTokens токенов ответа
 * @param estimated       токены промпта оценены, а не получены от модели
 * @param raw             сырой ответ модели
 * @param error           ошибка вызова модели или {@code null}
 */
public record RagControlAttempt(
        int n,
        boolean formatValid,
        List<String> errors,
        boolean refused,
        String answer,
        List<RagControlSchema.Source> sources,
        List<RagControlSchema.Quote> citations,
        long latencyMs,
        long firstTokenMs,
        Double tokensPerSecond,
        int promptTokens,
        int completionTokens,
        boolean estimated,
        String raw,
        String error
) {
    public RagControlAttempt {
        errors = errors == null ? List.of() : List.copyOf(errors);
        answer = answer == null ? "" : answer;
        sources = sources == null ? List.of() : List.copyOf(sources);
        citations = citations == null ? List.of() : List.copyOf(citations);
        raw = raw == null ? "" : raw;
        latencyMs = Math.max(0, latencyMs);
        firstTokenMs = Math.max(0, firstTokenMs);
        promptTokens = Math.max(0, promptTokens);
        completionTokens = Math.max(0, completionTokens);
    }
}
