package ru.pyshkov.huginn.core;

import java.math.BigDecimal;

public record TokenStats(
        int requestTokens,
        int lastCallTokens,
        int responseTokens,
        int historyTokens,
        int contextTokens,
        int contextLimit,
        double contextPercent,
        BigDecimal requestCostRub,
        BigDecimal chatCostRub
) {
}
