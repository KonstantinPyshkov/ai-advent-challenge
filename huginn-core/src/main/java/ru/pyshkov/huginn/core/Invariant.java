package ru.pyshkov.huginn.core;

import java.util.List;

/**
 * Одно правило проекта. Хранится в файле политики, в БД не редактируется.
 */
public record Invariant(
        String id,
        String source,
        String title,
        String category,
        String rule,
        String enforcement,
        List<String> terms,
        Double maxAmount,
        List<String> contextTerms,
        Boolean active) {

    public static final String FORBIDDEN_TERMS = "FORBIDDEN_TERMS";
    public static final String MAX_AMOUNT = "MAX_AMOUNT";

    public static final String SOURCE_SYSTEM = "system";
    public static final String SOURCE_USER = "user";

    public Invariant {
        terms = terms == null ? List.of() : List.copyOf(terms);
        contextTerms = contextTerms == null ? List.of() : List.copyOf(contextTerms);
    }
}
