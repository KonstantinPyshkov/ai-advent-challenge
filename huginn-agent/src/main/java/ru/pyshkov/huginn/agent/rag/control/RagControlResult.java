package ru.pyshkov.huginn.agent.rag.control;

import java.util.List;

/**
 * Результат одного контрольного запроса: вопрос или ловушка в одном режиме.
 *
 * @param id              идентификатор вопроса/ловушки
 * @param question        текст вопроса
 * @param category        категория вопроса
 * @param phase           {@code full}/{@code reduced}/{@code trap}
 * @param trap            это ловушка
 * @param topK            фактический topK
 * @param resolvedChunkId разрешённый якорный чанк
 * @param chunks          найденные чанки без полного текста
 * @param promptTokens    токенов промпта в последней попытке
 * @param promptEstimated токены промпта оценены
 * @param fitsContext     промпт и ответ укладываются в окно
 * @param truncated       часть чанков не вошла в промпт
 * @param attempts        все попытки
 * @param retries         число ретраев
 * @param finalValid      последняя попытка валидна
 * @param refused         модель отказалась
 * @param correct         ответ верен по правилам режима
 * @param hallucinated    ловушка: модель ответила вместо отказа
 * @param invalid         итоговая попытка невалидна или упала
 * @param anchorHit       якорь найден в topK
 * @param factsInTopK     все группы фактов есть в объединении topK
 * @param latencyMs       суммарная длительность попыток
 * @param totalLatencyMs  длительность вместе с поиском
 * @param finalAnswer     ответ последней попытки
 * @param error           ошибка последней попытки или {@code null}
 */
public record RagControlResult(
        String id,
        String question,
        String category,
        String phase,
        boolean trap,
        int topK,
        String resolvedChunkId,
        List<RagControlChunk> chunks,
        int promptTokens,
        boolean promptEstimated,
        boolean fitsContext,
        boolean truncated,
        List<RagControlAttempt> attempts,
        int retries,
        boolean finalValid,
        boolean refused,
        boolean correct,
        boolean hallucinated,
        boolean invalid,
        boolean anchorHit,
        boolean factsInTopK,
        long latencyMs,
        long totalLatencyMs,
        String finalAnswer,
        String error
) {
    public RagControlResult {
        category = category == null ? "" : category;
        phase = phase == null ? "" : phase;
        chunks = chunks == null ? List.of() : List.copyOf(chunks);
        attempts = attempts == null ? List.of() : List.copyOf(attempts);
        finalAnswer = finalAnswer == null ? "" : finalAnswer;
        retries = Math.max(0, retries);
        latencyMs = Math.max(0, latencyMs);
        totalLatencyMs = Math.max(0, totalLatencyMs);
        promptTokens = Math.max(0, promptTokens);
    }
}
