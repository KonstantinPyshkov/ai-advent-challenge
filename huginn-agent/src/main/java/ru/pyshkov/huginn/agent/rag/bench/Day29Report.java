package ru.pyshkov.huginn.agent.rag.bench;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Отчёт прогона Дня 29.
 *
 * <p>Отчёт пишется инкрементально после каждого вопроса и всегда содержит
 * статус: {@code running}, {@code completed}, {@code stopped} или
 * {@code failed}. Для demo {@code recommendation} и {@code memoryChoice}
 * равны {@code null}, а {@code selected.json} не пишется.</p>
 *
 * @param version         версия формата
 * @param scenario        {@code full} или {@code demo}
 * @param status          {@code running}, {@code completed}, {@code stopped}, {@code failed}
 * @param startedAt       старт в ISO-8601
 * @param finishedAt      финиш в ISO-8601 или {@code null}, пока прогон идёт
 * @param indexDb         путь к SQLite-индексу
 * @param strategy        стратегия нарезки
 * @param topK            число фрагментов RAG
 * @param maxOutputTokens лимит ответа
 * @param questionsPath   путь к файлу вопросов
 * @param variants        матрица вариантов
 * @param results         результаты по всем вариантам и вопросам
 * @param summary         сводка по вариантам
 * @param recommendation  выбранная конфигурация для full или {@code null}
 * @param memoryChoice    лучший вариант в бюджете памяти для full или {@code null}
 * @param error           причина сбоя или {@code null}
 */
public record Day29Report(
        int version,
        String scenario,
        String status,
        String startedAt,
        String finishedAt,
        String indexDb,
        String strategy,
        int topK,
        int maxOutputTokens,
        String questionsPath,
        List<Day29Variant> variants,
        List<Day29Result> results,
        List<Summary> summary,
        Recommendation recommendation,
        MemoryChoice memoryChoice,
        String error
) {

    public static final int VERSION = 1;
    public static final String RUNNING = "running";
    public static final String COMPLETED = "completed";
    public static final String STOPPED = "stopped";
    public static final String FAILED = "failed";

    public Day29Report {
        scenario = scenario == null ? "" : scenario;
        status = status == null ? "" : status;
        startedAt = startedAt == null ? "" : startedAt;
        finishedAt = finishedAt == null || finishedAt.isBlank() ? null : finishedAt;
        indexDb = indexDb == null ? "" : indexDb;
        strategy = strategy == null ? "" : strategy;
        questionsPath = questionsPath == null ? "" : questionsPath;
        variants = variants == null ? List.of() : List.copyOf(variants);
        results = results == null ? List.of() : List.copyOf(results);
        summary = summary == null ? List.of() : List.copyOf(summary);
        error = error == null || error.isBlank() ? null : error;
    }

    /** Новый отчёт в статусе {@code running}. */
    public static Day29Report create(String scenario, String indexDb, String strategy,
                                     int topK, int maxOutputTokens,
                                     String questionsPath, List<Day29Variant> variants) {
        return new Day29Report(VERSION, scenario, RUNNING, Instant.now().toString(),
                null, indexDb, strategy, topK, maxOutputTokens, questionsPath,
                variants, List.of(), List.of(), null, null, null);
    }

    public Day29Report withResults(List<Day29Result> newResults, List<Summary> newSummary) {
        return new Day29Report(version, scenario, status, startedAt, finishedAt, indexDb,
                strategy, topK, maxOutputTokens, questionsPath, variants, newResults,
                newSummary, recommendation, memoryChoice, error);
    }

    public Day29Report withStatus(String newStatus, String newError) {
        return new Day29Report(version, scenario, newStatus, startedAt, finishedAt, indexDb,
                strategy, topK, maxOutputTokens, questionsPath, variants, results, summary,
                recommendation, memoryChoice, newError);
    }

    public Day29Report withFinished(String newFinishedAt) {
        return new Day29Report(version, scenario, status, startedAt, newFinishedAt, indexDb,
                strategy, topK, maxOutputTokens, questionsPath, variants, results, summary,
                recommendation, memoryChoice, error);
    }

    public Day29Report withRecommendation(Recommendation value, MemoryChoice choice) {
        return new Day29Report(version, scenario, status, startedAt, finishedAt, indexDb,
                strategy, topK, maxOutputTokens, questionsPath, variants, results, summary,
                value, choice, error);
    }

    /**
     * Сводка по одному варианту.
     *
     * @param variantId            идентификатор варианта
     * @param label                подпись варианта
     * @param model                модель
     * @param quantization         квантование
     * @param numCtx               окно контекста
     * @param template             шаблон
     * @param correct              строго верных ответов (формат + факты)
     * @param contentCorrect       содержательно верных ответов (факты)
     * @param total                обработанных вопросов
     * @param valid                валидных схем
     * @param refused              отказов модели
     * @param ramBytesPeak         пик занятой RAM
     * @param sizeBytesPeak        пик полного размера модели
     * @param tokensPerSecondAvg   средняя скорость
     * @param firstTokenMsAvg      среднее время до первого токена
     * @param promptTokensAvg      среднее число токенов промпта
     * @param chunksInPromptMin    минимум фрагментов в промпте
     * @param chunksInPromptMax    максимум фрагментов в промпте
     * @param failed               вариант завершился сбоем
     * @param error                причина сбоя или {@code null}
     */
    public record Summary(
            String variantId,
            String label,
            String model,
            String quantization,
            int numCtx,
            String template,
            int correct,
            int contentCorrect,
            int total,
            int valid,
            int refused,
            long ramBytesPeak,
            long sizeBytesPeak,
            double tokensPerSecondAvg,
            double firstTokenMsAvg,
            double promptTokensAvg,
            int chunksInPromptMin,
            int chunksInPromptMax,
            boolean failed,
            String error
    ) {
        public Summary {
            variantId = variantId == null ? "" : variantId;
            label = label == null ? "" : label;
            model = model == null ? "" : model;
            quantization = quantization == null ? "" : quantization;
            template = template == null ? "" : template;
            error = error == null || error.isBlank() ? null : error;
            correct = Math.max(0, correct);
            contentCorrect = Math.max(0, contentCorrect);
            total = Math.max(0, total);
            valid = Math.max(0, valid);
            refused = Math.max(0, refused);
            ramBytesPeak = Math.max(0, ramBytesPeak);
            sizeBytesPeak = Math.max(0, sizeBytesPeak);
        }

        /**
         * Считает сводку по результатам варианта.
         *
         * @param variant матрица варианта
         * @param results результаты этого варианта
         * @param failure причина сбоя варианта или {@code null}
         * @return сводка
         */
        public static Summary of(Day29Variant variant, List<Day29Result> results,
                                 String failure) {
            List<Day29Result> safe = results == null ? List.of() : results;
            int correct = 0;
            int contentCorrect = 0;
            int valid = 0;
            int refused = 0;
            long ramPeak = 0;
            long sizePeak = 0;
            long tokens = 0;
            long tokensCount = 0;
            long firstToken = 0;
            long promptTokens = 0;
            int chunksMin = Integer.MAX_VALUE;
            int chunksMax = 0;
            for (Day29Result result : safe) {
                if (result.correct()) {
                    correct++;
                }
                if (result.contentCorrect()) {
                    contentCorrect++;
                }
                if (result.valid()) {
                    valid++;
                }
                if (result.refused()) {
                    refused++;
                }
                ramPeak = Math.max(ramPeak, result.ramBytes());
                sizePeak = Math.max(sizePeak, result.sizeBytes());
                if (result.tokensPerSecond() > 0) {
                    tokens += Math.round(result.tokensPerSecond() * 10.0);
                    tokensCount++;
                }
                firstToken += result.firstTokenMs();
                promptTokens += result.promptTokens();
                chunksMin = Math.min(chunksMin, result.chunksInPrompt());
                chunksMax = Math.max(chunksMax, result.chunksInPrompt());
            }
            int total = safe.size();
            double tokensAvg = tokensCount == 0 ? 0.0
                    : Math.round((tokens / 10.0) * 10.0 / tokensCount) / 10.0;
            double firstTokenAvg = total == 0 ? 0.0
                    : Math.round((firstToken * 10.0 / total)) / 10.0;
            double promptAvg = total == 0 ? 0.0
                    : Math.round((promptTokens * 10.0 / total)) / 10.0;
            int min = total == 0 ? 0 : chunksMin;
            return new Summary(variant.id(), variant.label(), variant.model(),
                    variant.quantization(), variant.numCtx(), variant.template(),
                    correct, contentCorrect, total, valid, refused, ramPeak, sizePeak,
                    tokensAvg,
                    firstTokenAvg, promptAvg, min, chunksMax,
                    failure != null, failure);
        }
    }

    /**
     * Выбранная конфигурация.
     *
     * @param variantId       идентификатор варианта
     * @param label           подпись
     * @param correct         верных ответов
     * @param total           вопросов
     * @param ramBytes        пик RAM
     * @param tokensPerSecond скорость
     * @param firstTokenMs    время до первого токена
     * @param reason          обоснование выбора
     */
    public record Recommendation(
            String variantId,
            String label,
            int correct,
            int total,
            long ramBytes,
            double tokensPerSecond,
            double firstTokenMs,
            String reason
    ) {
        public Recommendation {
            variantId = variantId == null ? "" : variantId;
            label = label == null ? "" : label;
            reason = reason == null ? "" : reason;
        }
    }

    /**
     * Лучший вариант, укладывающийся в бюджет памяти.
     *
     * @param budgetBytes бюджет
     * @param variantId   идентификатор варианта или {@code null}, если никто не влез
     * @param reason      обоснование
     */
    public record MemoryChoice(long budgetBytes, String variantId, String reason) {
        public MemoryChoice {
            variantId = variantId == null || variantId.isBlank() ? null : variantId;
            reason = reason == null ? "" : reason;
        }
    }

    /** Сводка по id варианта или {@code null}. */
    public Summary summaryFor(String variantId) {
        for (Summary item : summary) {
            if (item.variantId().equals(variantId)) {
                return item;
            }
        }
        return null;
    }

    /** Результаты варианта в порядке добавления. */
    public List<Day29Result> resultsFor(String variantId) {
        List<Day29Result> selected = new ArrayList<>();
        for (Day29Result result : results) {
            if (result.variantId().equals(variantId)) {
                selected.add(result);
            }
        }
        return List.copyOf(selected);
    }
}
