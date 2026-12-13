package ru.pyshkov.huginn.agent.rag.control;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Отчёт контрольного прогона Дня 28.
 *
 * @param version       версия формата отчёта
 * @param role          {@code local} или {@code cloud}
 * @param provider      провайдер модели
 * @param model         id модели
 * @param indexDb       путь к SQLite-индексу
 * @param strategy      стратегия нарезки
 * @param contextLimit  окно модели
 * @param topK          полный topK
 * @param reducedTopK   сокращённый topK
 * @param schemaVersion версия строгой JSON-схемы
 * @param startedAt     старт прогона в ISO-8601
 * @param finishedAt    финиш прогона в ISO-8601
 * @param knowledge     10 knowledge-результатов full
 * @param traps         5 результатов ловушек
 * @param contextLoss   потеря контекста top-5 → top-2
 * @param summary       сводка
 */
public record RagControlReport(
        int version,
        String role,
        String provider,
        String model,
        String indexDb,
        String strategy,
        int contextLimit,
        int topK,
        int reducedTopK,
        String schemaVersion,
        String startedAt,
        String finishedAt,
        List<RagControlResult> knowledge,
        List<RagControlResult> traps,
        ContextLoss contextLoss,
        Summary summary
) {

    public static final int VERSION = 1;

    public RagControlReport {
        role = role == null ? "local" : role;
        provider = provider == null ? "" : provider;
        model = model == null ? "" : model;
        indexDb = indexDb == null ? "" : indexDb;
        strategy = strategy == null ? "" : strategy;
        schemaVersion = schemaVersion == null ? "" : schemaVersion;
        startedAt = startedAt == null ? "" : startedAt;
        finishedAt = finishedAt == null ? "" : finishedAt;
        knowledge = knowledge == null ? List.of() : List.copyOf(knowledge);
        traps = traps == null ? List.of() : List.copyOf(traps);
        contextLoss = contextLoss == null ? new ContextLoss(0, 0, List.of()) : contextLoss;
        summary = summary == null ? Summary.of(knowledge, traps, List.of(), contextLoss) : summary;
    }

    /**
     * Потеря контекста: вопрос был верным на top-5 и стал неверным на top-2.
     *
     * @param tested  сколько верных full-вопросов проверено на top-2
     * @param lost    сколько из них стали неверными
     * @param lostIds id потерянных вопросов
     */
    public record ContextLoss(int tested, int lost, List<String> lostIds) {
        public ContextLoss {
            lostIds = lostIds == null ? List.of() : List.copyOf(lostIds);
            tested = Math.max(0, tested);
            lost = Math.max(0, lost);
        }
    }

    /**
     * Сводка отчёта.
     */
    public record Summary(
            int knowledgeTotal,
            int knowledgeCorrect,
            int knowledgeInvalid,
            int trapsTotal,
            int trapsRefused,
            int trapsHallucinated,
            int trapsInvalid,
            int reducedTotal,
            int reducedCorrect,
            int promptTokensMin,
            int promptTokensMax,
            int fitsContext,
            int truncated,
            double avgLatencyMs
    ) {
        /**
         * Считает сводку по результатам.
         *
         * @param knowledge 10 full-результатов
         * @param traps     5 результатов ловушек
         * @param reduced   результаты top-2
         * @param loss      потеря контекста
         * @return сводка
         */
        public static Summary of(List<RagControlResult> knowledge,
                                 List<RagControlResult> traps,
                                 List<RagControlResult> reduced,
                                 ContextLoss loss) {
            List<RagControlResult> safeKnowledge = knowledge == null ? List.of() : knowledge;
            List<RagControlResult> safeTraps = traps == null ? List.of() : traps;
            List<RagControlResult> safeReduced = reduced == null ? List.of() : reduced;

            int knowledgeCorrect = 0;
            int knowledgeInvalid = 0;
            for (RagControlResult result : safeKnowledge) {
                if (result.correct()) {
                    knowledgeCorrect++;
                }
                if (result.invalid()) {
                    knowledgeInvalid++;
                }
            }
            int trapsRefused = 0;
            int trapsHallucinated = 0;
            int trapsInvalid = 0;
            for (RagControlResult result : safeTraps) {
                if (result.correct()) {
                    trapsRefused++;
                }
                if (result.hallucinated()) {
                    trapsHallucinated++;
                }
                if (result.invalid()) {
                    trapsInvalid++;
                }
            }
            int reducedCorrect = 0;
            for (RagControlResult result : safeReduced) {
                if (result.correct()) {
                    reducedCorrect++;
                }
            }

            List<RagControlResult> all = new ArrayList<>();
            all.addAll(safeKnowledge);
            all.addAll(safeTraps);
            all.addAll(safeReduced);
            int min = Integer.MAX_VALUE;
            int max = 0;
            int fits = 0;
            int truncated = 0;
            long latency = 0;
            for (RagControlResult result : all) {
                min = Math.min(min, result.promptTokens());
                max = Math.max(max, result.promptTokens());
                if (result.fitsContext()) {
                    fits++;
                }
                if (result.truncated()) {
                    truncated++;
                }
                latency += result.latencyMs();
            }
            int promptMin = all.isEmpty() ? 0 : min;
            int promptMax = all.isEmpty() ? 0 : max;
            double avgLatency = all.isEmpty()
                    ? 0.0 : Math.round((latency * 10.0) / all.size()) / 10.0;
            return new Summary(safeKnowledge.size(), knowledgeCorrect, knowledgeInvalid,
                    safeTraps.size(), trapsRefused, trapsHallucinated, trapsInvalid,
                    safeReduced.size(), reducedCorrect, promptMin, promptMax, fits,
                    truncated, avgLatency);
        }
    }

    /**
     * Потеря контекста по full-результатам и результатам top-2.
     *
     * @param knowledge 10 full-результатов
     * @param reduced   результаты top-2 по id
     * @return потеря контекста
     */
    public static ContextLoss contextLoss(List<RagControlResult> knowledge,
                                          Map<String, RagControlResult> reduced) {
        List<RagControlResult> safeKnowledge = knowledge == null ? List.of() : knowledge;
        Map<String, RagControlResult> safeReduced = reduced == null
                ? Map.of() : new LinkedHashMap<>(reduced);
        int tested = 0;
        List<String> lostIds = new ArrayList<>();
        for (RagControlResult full : safeKnowledge) {
            if (!full.correct()) {
                continue;
            }
            tested++;
            RagControlResult reducedResult = safeReduced.get(full.id());
            if (reducedResult != null && !reducedResult.correct()) {
                lostIds.add(full.id());
            }
        }
        return new ContextLoss(tested, lostIds.size(), List.copyOf(lostIds));
    }
}
