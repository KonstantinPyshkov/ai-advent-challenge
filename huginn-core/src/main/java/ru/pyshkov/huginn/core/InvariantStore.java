package ru.pyshkov.huginn.core;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Аудит политики: последняя применённая версия, история изменений и блокировки.
 * Сами правила в БД не редактируются, источник истины — файлы.
 */
public interface InvariantStore {

    record State(String scopeKey, int version, String json, Instant appliedAt) {
    }

    Optional<State> state(String scopeKey);

    void saveState(State state);

    void appendChange(InvariantChange change);

    /**
     * История изменений. При {@code sessionId == null} возвращаются все записи,
     * иначе — глобальные и записи указанного чата.
     */
    List<InvariantChange> changes(String sessionId, int limit);

    void appendCheck(InvariantCheck check);

    List<InvariantCheck> checks(String sessionId, int limit);

    int checkCount(String sessionId);

    void deleteSession(String sessionId);
}
