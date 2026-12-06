package ru.pyshkov.huginn.agent.rag;

import java.util.List;

/**
 * Разобранный RAG-ответ: чистый текст, источники, цитаты и итоги сверки.
 *
 * @param answer         очищенный ответ без служебных блоков
 * @param refusal        модель отказалась отвечать
 * @param refusalReason  {@code no-answer}, {@code threshold} или пустая строка
 * @param sources        источники из ответа модели
 * @param quotes         цитаты из ответа модели
 * @param verifiedCount  подтверждённых цитат
 * @param unverifiedCount неподтверждённых цитат
 * @param sourcesPresent модель вернула блок источников
 * @param quotesPresent  модель вернула блок цитат
 * @param parseError     понятное описание ошибок разбора или пустая строка
 */
public record RagAnswer(String answer,
                        boolean refusal,
                        String refusalReason,
                        List<RagSource> sources,
                        List<RagQuote> quotes,
                        int verifiedCount,
                        int unverifiedCount,
                        boolean sourcesPresent,
                        boolean quotesPresent,
                        String parseError) {

    public RagAnswer {
        answer = answer == null ? "" : answer;
        refusalReason = refusalReason == null ? "" : refusalReason;
        sources = sources == null ? List.of() : List.copyOf(sources);
        quotes = quotes == null ? List.of() : List.copyOf(quotes);
        parseError = parseError == null ? "" : parseError;
        int total = quotes.size();
        if (verifiedCount < 0) {
            verifiedCount = 0;
        }
        if (verifiedCount > total) {
            verifiedCount = total;
        }
        if (unverifiedCount < 0) {
            unverifiedCount = 0;
        }
        if (verifiedCount + unverifiedCount != total) {
            unverifiedCount = total - verifiedCount;
        }
    }

    /** Детерминированный отказ без источников и цитат. */
    public static RagAnswer refusal(String answer, String reason) {
        return new RagAnswer(answer == null ? "" : answer, true, reason,
                List.of(), List.of(), 0, 0, false, false, "");
    }

    /**
     * Все источники ответа прочитаны из памяти задачи.
     *
     * <p>Пустой список источников даёт {@code false}: правило не должно
     * срабатывать вакуумно на ответе без источников.</p>
     *
     * @return {@code true}, если список непуст и каждый источник —
     *         {@code origin="memory"}
     */
    public boolean memoryOnlySources() {
        return !sources.isEmpty()
                && sources.stream().allMatch(source ->
                        RagSource.ORIGIN_MEMORY.equals(source.origin()));
    }
}
