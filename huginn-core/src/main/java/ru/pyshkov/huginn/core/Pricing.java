package ru.pyshkov.huginn.core;

import java.math.BigDecimal;

public record Pricing(
        BigDecimal inputPerMillion,
        BigDecimal outputPerMillion,
        String currency
) {
}
