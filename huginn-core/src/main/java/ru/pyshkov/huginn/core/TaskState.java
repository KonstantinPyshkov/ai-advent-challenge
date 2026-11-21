package ru.pyshkov.huginn.core;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Полное состояние задачи. Хранится в SQLite: позиция в конечном автомате,
 * ответы анкеты, утверждённый план и результат выполнения.
 */
public record TaskState(
        String sessionId,
        TaskStage stage,
        String step,
        String expectedAction,
        String note,
        boolean paused,
        boolean enabled,
        boolean validationPassed,
        String validationMessage,
        Map<String, String> data,
        Instant createdAt,
        Instant updatedAt
) {

    public TaskState {
        stage = stage == null ? TaskStage.INTAKE : stage;
        step = step == null ? "" : step;
        expectedAction = expectedAction == null ? "" : expectedAction;
        note = note == null ? "" : note;
        validationMessage = validationMessage == null ? "" : validationMessage;
        Map<String, String> copy = new LinkedHashMap<>();
        if (data != null) {
            data.forEach((key, value) -> {
                if (key != null && value != null) {
                    copy.put(key, value);
                }
            });
        }
        data = Collections.unmodifiableMap(copy);
        createdAt = createdAt == null ? Instant.now() : createdAt;
        updatedAt = updatedAt == null ? createdAt : updatedAt;
    }
}
