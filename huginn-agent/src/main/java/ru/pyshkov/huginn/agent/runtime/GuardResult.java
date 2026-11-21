package ru.pyshkov.huginn.agent.runtime;

import java.util.List;

/**
 * Результат проверки ответа guard-ом.
 */
public record GuardResult(boolean blocked, String content, List<String> titles, int count) {

    public GuardResult {
        titles = titles == null ? List.of() : List.copyOf(titles);
    }
}
