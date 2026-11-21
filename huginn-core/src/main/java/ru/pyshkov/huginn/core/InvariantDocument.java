package ru.pyshkov.huginn.core;

import java.util.List;

/**
 * Содержимое одного файла политики: глобального или локального для чата.
 */
public record InvariantDocument(
        Integer version,
        String changeReason,
        String updatedAt,
        List<Invariant> invariants) {

    public static final String EMPTY_REASON = "Инвариантов нет";

    public InvariantDocument {
        invariants = invariants == null ? List.of() : List.copyOf(invariants);
    }

    public static InvariantDocument empty(int version, String reason) {
        return new InvariantDocument(version, reason, null, List.of());
    }
}
