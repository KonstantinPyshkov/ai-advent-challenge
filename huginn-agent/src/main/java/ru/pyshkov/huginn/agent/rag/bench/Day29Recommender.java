package ru.pyshkov.huginn.agent.rag.bench;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Выбор победителя прогона Дня 29.
 *
 * <p>Правило: больше верных ответов; при равенстве — выше скорость
 * ({@code tokensPerSecond}); затем меньше {@code ramBytesPeak}. Варианты,
 * завершившиеся сбоем, не участвуют. {@code memoryChoice} — лучший вариант
 * среди уложившихся в бюджет памяти.</p>
 */
public final class Day29Recommender {

    /** Ранжирование: correct ↓, tokens/s ↓, RAM ↑, id для стабильности. */
    private static final Comparator<Day29Report.Summary> RANKING =
            Comparator.comparingInt(Day29Report.Summary::correct).reversed()
                    .thenComparing(Comparator.comparingDouble(
                            Day29Report.Summary::tokensPerSecondAvg).reversed())
                    .thenComparingLong(Day29Report.Summary::ramBytesPeak)
                    .thenComparing(Day29Report.Summary::variantId);

    /**
     * Выбирает лучший вариант.
     *
     * @param summaries сводки вариантов
     * @return рекомендация или {@code null}, если пригодных вариантов нет
     */
    public Day29Report.Recommendation recommend(List<Day29Report.Summary> summaries) {
        List<Day29Report.Summary> ranked = ranked(summaries);
        if (ranked.isEmpty()) {
            return null;
        }
        Day29Report.Summary winner = ranked.get(0);
        Day29Report.Summary runnerUp = ranked.size() > 1 ? ranked.get(1) : null;
        return new Day29Report.Recommendation(winner.variantId(), winner.label(),
                winner.correct(), winner.total(), winner.ramBytesPeak(),
                winner.tokensPerSecondAvg(), winner.firstTokenMsAvg(),
                reason(winner, runnerUp));
    }

    /**
     * Выбирает лучший вариант в бюджете памяти.
     *
     * @param summaries  сводки вариантов
     * @param budgetBytes бюджет в байтах
     * @return выбор; {@code variantId=null}, если никто не уложился
     */
    public Day29Report.MemoryChoice memoryChoice(List<Day29Report.Summary> summaries,
                                                 long budgetBytes) {
        long budget = Math.max(0, budgetBytes);
        List<Day29Report.Summary> eligible = new ArrayList<>();
        for (Day29Report.Summary summary : safe(summaries)) {
            if (!summary.failed() && summary.ramBytesPeak() <= budget) {
                eligible.add(summary);
            }
        }
        eligible.sort(RANKING);
        if (eligible.isEmpty()) {
            return new Day29Report.MemoryChoice(budget, null,
                    "Ни один вариант не уложился в бюджет памяти "
                            + budget + " Б");
        }
        Day29Report.Summary winner = eligible.get(0);
        return new Day29Report.MemoryChoice(budget, winner.variantId(),
                "RAM " + winner.ramBytesPeak() + " Б не превышает бюджет "
                        + budget + " Б; верных " + winner.correct() + " из "
                        + winner.total() + ".");
    }

    /**
     * Собирает артефакт {@code selected.json} для полного прогона.
     *
     * @param report отчёт с рекомендацией
     * @return выбранная конфигурация или {@code null}, если рекомендации нет
     */
    public Selected selected(Day29Report report) {
        if (report == null || report.recommendation() == null) {
            return null;
        }
        Day29Report.Recommendation choice = report.recommendation();
        Day29Variant variant = variant(report, choice.variantId());
        if (variant == null) {
            return null;
        }
        return new Selected(report.scenario(), variant.model(), variant.quantization(),
                variant.numCtx(), variant.template(), report.topK(), choice.correct(),
                choice.total(), choice.ramBytes(), choice.tokensPerSecond(),
                choice.firstTokenMs(), report.indexDb(), report.strategy(),
                Instant.now().toString(), choice.reason());
    }

    private static List<Day29Report.Summary> ranked(List<Day29Report.Summary> summaries) {
        List<Day29Report.Summary> eligible = new ArrayList<>();
        for (Day29Report.Summary summary : safe(summaries)) {
            if (!summary.failed()) {
                eligible.add(summary);
            }
        }
        eligible.sort(RANKING);
        return eligible;
    }

    private static List<Day29Report.Summary> safe(List<Day29Report.Summary> summaries) {
        if (summaries == null) {
            return List.of();
        }
        List<Day29Report.Summary> result = new ArrayList<>(summaries.size());
        for (Day29Report.Summary summary : summaries) {
            if (summary != null) {
                result.add(summary);
            }
        }
        return result;
    }

    private static Day29Variant variant(Day29Report report, String variantId) {
        if (variantId == null) {
            return null;
        }
        for (Day29Variant variant : report.variants()) {
            if (variant.id().equals(variantId)) {
                return variant;
            }
        }
        return null;
    }

    private static String reason(Day29Report.Summary winner,
                                 Day29Report.Summary runnerUp) {
        StringBuilder text = new StringBuilder();
        text.append("Верных ").append(winner.correct()).append(" из ")
                .append(winner.total()).append("; RAM ")
                .append(winner.ramBytesPeak()).append(" Б; скорость ")
                .append(format(winner.tokensPerSecondAvg())).append(" ток/с.");
        if (runnerUp != null) {
            if (winner.correct() > runnerUp.correct()) {
                text.append(" Больше верных, чем у второго места (")
                        .append(runnerUp.variantId()).append(": ")
                        .append(runnerUp.correct()).append(").");
            } else if (winner.tokensPerSecondAvg() > runnerUp.tokensPerSecondAvg()) {
                text.append(" При равенстве верных выше скорость, чем у ")
                        .append(runnerUp.variantId()).append(" (")
                        .append(format(runnerUp.tokensPerSecondAvg())).append(" ток/с).");
            } else if (winner.ramBytesPeak() < runnerUp.ramBytesPeak()) {
                text.append(" При равенстве верных и скорости меньше RAM, чем у ")
                        .append(runnerUp.variantId()).append(" (")
                        .append(runnerUp.ramBytesPeak()).append(" Б).");
            } else {
                text.append(" При полном равенстве выбран по стабильному порядку id.");
            }
        }
        return text.toString();
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    /**
     * Артефакт {@code config/day29/selected.json}.
     *
     * @param scenario        сценарий
     * @param model           модель
     * @param quantization    квантование
     * @param numCtx          окно контекста
     * @param template        шаблон
     * @param topK            число фрагментов
     * @param correct         верных ответов
     * @param total           вопросов
     * @param ramBytes        пик RAM
     * @param tokensPerSecond скорость
     * @param firstTokenMs    время до первого токена
     * @param indexDb         путь к индексу
     * @param strategy        стратегия нарезки
     * @param selectedAt      момент выбора в ISO-8601
     * @param reason          обоснование
     */
    public record Selected(
            String scenario,
            String model,
            String quantization,
            int numCtx,
            String template,
            int topK,
            int correct,
            int total,
            long ramBytes,
            double tokensPerSecond,
            double firstTokenMs,
            String indexDb,
            String strategy,
            String selectedAt,
            String reason
    ) {
    }
}
