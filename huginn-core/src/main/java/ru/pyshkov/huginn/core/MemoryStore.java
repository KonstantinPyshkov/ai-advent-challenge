package ru.pyshkov.huginn.core;

import java.util.List;
import java.util.Optional;

public interface MemoryStore {

    List<MemoryRecord> list(MemoryLayer layer, String scopeId);

    Optional<MemoryRecord> find(MemoryLayer layer, String scopeId, String key);

    /**
     * Атомарно сохраняет актуальное состояние факта и запись журнала.
     * {@code record} может быть null, если меняется только журнал.
     */
    void apply(MemoryRecord record, MemoryChange change);

    /** Очищает слой и возвращает число удалённых записей. */
    int clear(MemoryLayer layer, String scopeId);

    void delete(String id);

    /** Журнал изменений, сделанных из указанного чата. */
    List<MemoryChange> changes(String sessionId, int limit);

    /** Последняя очистка рабочей памяти в этом чате. */
    Optional<MemoryChange> lastCleanup(String sessionId);
}
