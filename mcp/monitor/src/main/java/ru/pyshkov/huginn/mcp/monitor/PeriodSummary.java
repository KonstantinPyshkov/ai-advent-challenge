package ru.pyshkov.huginn.mcp.monitor;

import java.math.BigDecimal;

/** Агрегат накопленного за период: только числа, без списка всех записей. */
public record PeriodSummary(
        int count,
        BigDecimal min,
        BigDecimal max,
        BigDecimal avg,
        Reading first,
        Reading last
) {

    public record Reading(String at, String last) {
    }

    public static PeriodSummary empty() {
        return new PeriodSummary(0, null, null, null, null, null);
    }
}
