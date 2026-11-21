package ru.pyshkov.huginn.core;

import java.util.List;

public interface MemoryStore {
    List<MemoryRecord> list(MemoryLayer layer, String scopeId);
    MemoryRecord upsert(MemoryLayer layer, String scopeId, String key, String value, String source);
    void clear(MemoryLayer layer, String scopeId);
    void delete(String id);
}
