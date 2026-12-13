package ru.pyshkov.huginn.agent.rag.bench;

import java.util.List;

/**
 * Результат одного вопроса одного варианта Дня 29.
 *
 * @param variantId        идентификатор варианта
 * @param questionId       идентификатор вопроса
 * @param questionIndex    индекс вопроса внутри варианта, с нуля
 * @param correct          строгая верность: схема и факты
 * @param contentCorrect   содержательная верность: факты, даже без валидной схемы
 * @param valid            JSON-схема валидна
 * @param refused          модель отказалась
 * @param answer           очищенный ответ для чата и отчёта
 * @param promptTokens     токенов промпта
 * @param completionTokens токенов ответа
 * @param ramBytes         занятая RAM (size_vram) после ответа
 * @param sizeBytes        полный размер модели после ответа
 * @param loadMs           время загрузки модели при переключении/прогреве
 * @param firstTokenMs     время до первого токена
 * @param tokensPerSecond  скорость генерации
 * @param latencyMs        длительность хода целиком
 * @param chunksInPrompt   сколько фрагментов вошло в промпт
 * @param chunksTotal      сколько фрагментов нашёл поиск
 * @param truncated        часть фрагментов не вошла в бюджет
 * @param error            ошибка модели или {@code null}
 * @param errors           причины невалидности JSON-схемы или пустой список
 */
public record Day29Result(
        String variantId,
        String questionId,
        int questionIndex,
        boolean correct,
        boolean contentCorrect,
        boolean valid,
        boolean refused,
        String answer,
        int promptTokens,
        int completionTokens,
        long ramBytes,
        long sizeBytes,
        long loadMs,
        long firstTokenMs,
        double tokensPerSecond,
        long latencyMs,
        int chunksInPrompt,
        int chunksTotal,
        boolean truncated,
        String error,
        List<String> errors
) {
    public Day29Result {
        variantId = variantId == null ? "" : variantId;
        questionId = questionId == null ? "" : questionId;
        answer = answer == null ? "" : answer;
        questionIndex = Math.max(0, questionIndex);
        promptTokens = Math.max(0, promptTokens);
        completionTokens = Math.max(0, completionTokens);
        ramBytes = Math.max(0, ramBytes);
        sizeBytes = Math.max(0, sizeBytes);
        loadMs = Math.max(0, loadMs);
        firstTokenMs = Math.max(0, firstTokenMs);
        latencyMs = Math.max(0, latencyMs);
        chunksInPrompt = Math.max(0, chunksInPrompt);
        chunksTotal = Math.max(0, chunksTotal);
        error = error == null || error.isBlank() ? null : error;
        errors = errors == null ? List.of() : List.copyOf(errors);
    }
}
