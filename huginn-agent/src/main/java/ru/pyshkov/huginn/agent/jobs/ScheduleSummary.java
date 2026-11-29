package ru.pyshkov.huginn.agent.jobs;

import java.math.BigDecimal;
import java.time.Instant;

/** Числа сводки: успешные замеры и ошибки считаются раздельно. */
public record ScheduleSummary(
        int collects,
        int errors,
        int quotes,
        BigDecimal min,
        BigDecimal max,
        BigDecimal avg,
        String firstAt,
        String firstLast,
        String lastAt,
        String lastLast,
        Instant periodFrom,
        Instant periodTo,
        String text
) {
}
