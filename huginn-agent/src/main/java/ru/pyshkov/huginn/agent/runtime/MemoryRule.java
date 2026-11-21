package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.core.MemoryKind;

import java.util.List;

/** Одно правило памяти: канонический ключ, тип и алиасы. */
public record MemoryRule(String key, String title, MemoryKind kind, List<String> aliases) {

    public MemoryRule {
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
    }
}
